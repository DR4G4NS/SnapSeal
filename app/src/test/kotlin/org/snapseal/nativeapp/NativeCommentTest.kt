package org.snapseal.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeCommentTest {
    private val id = "aaaaaaa1111"
    private val url = "$YT_WEB/watch?v=$id"
    private val channel = "UC1111111111111111111111"
    private val section = "comments-section"

    private fun page(
        video: String = id, target: String = section, content: JSONArray = feedArray(feedCursor("default", true))
    ): String {
        val block = feedObject("itemSectionRenderer" to feedObject("targetId" to target, "contents" to content))
        val watch = feedObject("results" to feedObject("results" to feedObject("contents" to feedArray(block))))
        return feedHtml(feedObject("currentVideoEndpoint" to feedObject("watchEndpoint" to feedObject("videoId" to video)),
            "contents" to feedObject("twoColumnWatchNextResults" to watch)))
    }

    private fun header(newest: Boolean): JSONObject {
        val menu = feedArray(feedObject("selected" to !newest, "serviceEndpoint" to feedCommand("top", true)),
            feedObject("selected" to newest, "serviceEndpoint" to feedCommand("newest", true)))
        return feedObject("commentsHeaderRenderer" to feedObject("sortMenu" to feedObject(
            "sortFilterSubMenuRenderer" to feedObject("subMenuItems" to menu))))
    }

    private fun view(id: String, thread: Boolean = true, cursor: String = ""): JSONObject {
        val view = feedObject("commentId" to id, "commentKey" to "key-$id", "toolbarStateKey" to "heart-$id")
        if (!thread) return feedObject("commentViewModel" to view)
        val node = feedObject("commentViewModel" to feedObject("commentViewModel" to view))
        if (cursor.isNotEmpty()) node.put("replies", feedObject("commentRepliesRenderer" to
            feedObject("targetId" to "comment-replies-item-$id", "contents" to feedArray(feedCursor(cursor, true)))))
        return feedObject("commentThreadRenderer" to node)
    }

    private fun payload(id: String): JSONObject {
        val properties = feedObject("commentId" to id, "content" to feedObject("content" to "Texto $id"),
            "publishedTime" to "hace un día", "isPinned" to (id == "root"), "replyLevel" to if ('.' in id) 1 else 0)
        val author = feedObject("displayName" to "Autor", "channelId" to channel, "isCreator" to (id == "root"),
            "avatarThumbnailUrl" to "https://yt3.ggpht.com/sample")
        val toolbar = feedObject("likeCountNotliked" to "5,4 k", "likeCountA11y" to "5.421 Me gusta",
            "replyCount" to "2", "replyCountA11y" to "2 respuestas")
        val entry = feedObject("key" to "key-$id", "properties" to properties, "author" to author, "toolbar" to toolbar)
        return feedObject("payload" to feedObject("commentEntityPayload" to entry))
    }

    private fun response(rows: JSONArray, vararg ids: String, target: String = section): String {
        val changes = feedArray(payload("unused"))
        for (id in ids) {
            changes.put(payload(id))
            val heart = if (id == "root") "TOOLBAR_HEART_STATE_HEARTED" else "TOOLBAR_HEART_STATE_UNHEARTED"
            val toolbar = feedObject("key" to "heart-$id", "heartState" to heart)
            changes.put(feedObject("payload" to feedObject("engagementToolbarStateEntityPayload" to toolbar)))
        }
        val actions = feedArray(feedBatch("related", feedArray(view("unused"))), feedBatch(target, rows))
        return feedObject("onResponseReceivedEndpoints" to actions,
            "frameworkUpdates" to feedObject("entityBatchUpdate" to feedObject("mutations" to changes))).toString()
    }

    @Test fun newestReplacesDefaultThenPaginatesAndBindsOnlyTheRequestedReplies() = runBlocking {
        val cursors = mutableListOf<String>()
        val output = NativeComment.load("$YT_WEB/shorts/$id?feature=share", true, 8, "pt", true) { link, headers, body ->
            assertEquals("Strict", headers["YouTube-Restrict"])
            assertEquals("pt", headers["Accept-Language"])
            if (body == null) {
                assertEquals(url, link)
                page()
            } else {
                assertEquals("$YT_WEB/youtubei/v1/next?prettyPrint=false", link)
                assertEquals(url, headers["Referer"])
                val token = body.text("continuation")
                cursors.add(token)
                when (token) {
                    "default" -> response(feedArray(header(false), view("old"), feedCursor("stale", true)), "old")
                    "newest" -> response(feedArray(header(true), view("root", cursor = "children"),
                        feedCursor("more", true)), "root")
                    "more" -> response(feedArray(view("root"), view("other"), feedCursor("more", true)), "other", "root")
                    "children" -> response(feedArray(view("unrelated.1", false), view("root.1", false),
                        view("root.2", false), view("root.3", false)), "unrelated.1", "root.1", "root.2", "root.3",
                        target = "comment-replies-item-root")
                    else -> error("Unexpected cursor")
                }
            }
        }!!
        assertEquals(listOf("default", "newest", "more", "children"), cursors)
        assertEquals(listOf("root", "root.1", "root.2", "other"), output.map { it.id })
        assertEquals(listOf("", "root", "root", ""), output.map { it.parent })
        val root = output.first()
        assertTrue(root.heart && root.pinned && root.creator)
        assertFalse(output.last().heart)
        assertEquals("Texto root", root.body)
        assertEquals("$YT_WEB/channel/$channel", root.channel)
        assertEquals("https://yt3.ggpht.com/sample", root.avatar)
        assertEquals(5421, root.likes)
        assertEquals(2, root.replies)
        assertEquals(0L, root.timestamp)
    }

    @Test fun selectedReplyThreadReusesThePreviewAndReadsTheMatchingContinuationOnce() = runBlocking {
        val cursors = mutableListOf<String>()
        val result = NativeComment.load(url, false, 8, "es", true) { _, headers, body ->
            assertEquals("Strict", headers["YouTube-Restrict"])
            if (body == null) page() else {
                val cursor = body.text("continuation")
                cursors.add(cursor)
                when (cursor) {
                    "default" -> response(feedArray(view("root", cursor = "first")), "root")
                    "first" -> {
                        val next = feedObject("continuationItemRenderer" to feedObject("button" to feedObject(
                            "buttonRenderer" to feedObject("command" to feedCommand("second", true)))))
                        response(feedArray(view("root.1", false), view("root.2", false),
                            view("root.3", false), next), "root.1", "root.2", "root.3",
                            target = "comment-replies-item-root")
                    }
                    "second" -> response(feedArray(view("root.3", false), view("other.9", false),
                        view("root.4", false), feedCursor("second", true)), "root.3", "other.9", "root.4",
                        target = "comment-replies-item-root")
                    else -> error("Unexpected request")
                }
            }
        }!!
        assertEquals(listOf("root", "root.1", "root.2"), result.map { it.id })
        val root = result.first()
        val replies = requireNotNull(root.discussion)
        assertTrue(replies.matches(url, "root", "es", true))
        assertFalse(replies.matches(url + "x", "root", "es", true))
        assertFalse(replies.matches(url, "other", "es", true))
        assertFalse(replies.matches(url, "root", "pt", true))
        assertFalse(replies.matches(url, "root", "es", false))
        assertNull(root.copy().discussion)
        val first = replies.read(0)
        assertEquals(listOf("root.1", "root.2", "root.3"), first.items.map { it.id })
        assertTrue(first.more)
        assertEquals(listOf("default", "first"), cursors)
        val final = replies.read(3)
        assertEquals(listOf("root.4"), final.items.map { it.id })
        assertFalse(final.more)
        assertEquals(final, replies.read(3))
        assertEquals(4, replies.read(0).items.size)
        assertEquals(listOf("default", "first", "second"), cursors)
    }

    @Test fun unrelatedReplySectionCannotBeAppendedToAnOpenedThread() = runBlocking {
        val rows = NativeComment.load(url, false, 1, "es", false) { _, _, data ->
            when (data?.text("continuation")) {
                null -> page()
                "default" -> response(feedArray(view("thread", cursor = "next")), "thread")
                "next" -> response(feedArray(view("thread.1", false)), "thread.1",
                    target = "comment-replies-item-foreign")
                else -> error("Unexpected request")
            }
        }!!
        val result = requireNotNull(rows.single().discussion).read(0)
        assertTrue(result.items.isEmpty())
        assertFalse(result.more)
    }

    @Test fun noCrossVideoCommentsAndNoFallbackToSuggestions() = runBlocking {
        val unsupported = listOf(page("bbbbbbb2222"), page(target = "related"),
            page(content = feedArray(feedCursor("not-next"))), page(content = feedArray()))
        for (initial in unsupported) {
            val value = NativeComment.load(url, false, 40, "es", false) { _, _, payload ->
                assertNull(payload)
                initial
            }
            assertNull(value)
        }
        val noMatch = NativeComment.load(url, false, 40, "es", false) { _, _, payload ->
            if (payload == null) page() else response(feedArray(view("row")), "row", target = "wrong-target")
        }
        assertNull(noMatch)
    }

    @Test fun unavailableOrderingOrMismatchedSelectionNeverMasqueradesAsNewest() = runBlocking {
        for (header in listOf(null, header(false))) {
            val value = NativeComment.load(url, true, 40, "es", false) { _, _, body ->
                if (body == null) page() else {
                    val rows = feedArray(view("old"))
                    if (header != null) rows.put(header)
                    response(rows, "old")
                }
            }
            assertNull(value)
        }
    }

    @Test fun directRenderedCommentsKeepRealChildrenAndRejectForeignAvatars() = runBlocking {
        val parent = feedObject("commentId" to "classic", "authorText" to "Autora",
            "contentText" to feedObject("runs" to feedArray(feedObject("text" to "Uno "), feedObject("text" to "dos"))),
            "authorThumbnail" to feedObject("thumbnails" to feedArray(feedObject("url" to "https://example.org/photo"))),
            "timestamp" to 1_700_000_001L, "authorIsChannelOwner" to true,
            "voteCount" to feedObject("simpleText" to "1.2K"), "pinnedCommentBadge" to feedObject())
        val child = feedObject("commentRenderer" to feedObject("commentId" to "classic.1", "contentText" to "Respuesta"))
        val thread = feedObject("comment" to feedObject("commentRenderer" to parent),
            "replies" to feedObject("commentRepliesRenderer" to feedObject("contents" to feedArray(child))))
        val rows = feedArray(feedObject("commentThreadRenderer" to thread))
        val output = NativeComment.load(url, false, 4, "en", false) { _, _, body ->
            assertNull(body)
            page(content = rows)
        }!!
        assertEquals(2, output.size)
        assertEquals("Uno dos", output.first().body)
        assertEquals(1200, output.first().likes)
        assertEquals("classic", output.last().parent)
        assertEquals(1_700_000_001L, output.first().timestamp)
        assertTrue(output.first().avatar.isEmpty())
        assertTrue(output.first().creator && output.first().pinned)
    }

    @Test fun cancellationAndHttpRestrictionsAreTerminal() = runBlocking {
        for (reason in listOf(CancellationException("stop"), NativeHttpError(403))) {
            var called = 0
            try {
                NativeComment.load(url, false, 40, "es", false) { _, _, body ->
                    called++
                    if (body == null) page() else throw reason
                }
                fail("The transport error should propagate")
            } catch (e: Exception) {
                assertEquals(reason.javaClass, e.javaClass)
                assertEquals(reason.message, e.message)
                // Debug coroutine recovery can wrap the original exception to
                // restore its stack. It must still be the same failure.
                assertTrue(generateSequence<Throwable>(e) { it.cause }.take(8).any { it === reason })
            }
            assertEquals(2, called)
        }
    }
}
