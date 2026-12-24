package org.snapseal.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val SECTION = "comments-section"
private val commentKey = Regex("""[A-Za-z0-9_.-]{1,150}""")
private val nextAction = NativeFeedAction.NEXT

private fun initialThreads(data: JSONObject, id: String): JSONArray? {
    val selected = data.ytAt("currentVideoEndpoint", "watchEndpoint")?.text("videoId")
    if (selected != id) return null
    val root = data.ytAt("contents", "twoColumnWatchNextResults", "results", "results")
        ?: data.ytAt("contents", "singleColumnWatchNextResults", "results", "results")
    val section = root?.optJSONArray("contents").ytRows(30)
        .mapNotNull { it.optJSONObject("itemSectionRenderer") }
        .firstOrNull { it.text("targetId") == SECTION } ?: return null
    return section.optJSONArray("contents")
}

private fun JSONArray?.replyCursor(): String? = nextAction.cursor(this) ?: ytRows(120)
    .firstNotNullOfOrNull { row ->
        nextAction.token(row.ytAt("continuationItemRenderer", "button", "buttonRenderer", "command"))
    }

private fun String.asChannel() = if (publicChannelId.matches(this)) "$YT_WEB/channel/$this" else ""
private fun String.asCount() = feedCount().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
private fun JSONObject.commentTime(): Long {
    // A localized relative date is not an exact publication timestamp.
    val timestamp = optLong("timestamp", optLong("publishedTimeSeconds"))
    return timestamp.takeIf { it in 1L..253_402_300_799L } ?: 0L
}

private data class PublicThread(
    val parent: Comment, val replies: List<Comment>, val target: String, val cursor: String?
)

/** YouTube separates comment text from rendered rows. Resolve a payload only
 * when an actual row links to it. Unreferenced mutations are not comments. */
private class PublicComments(response: JSONObject, val rows: JSONArray) {
    private val entries = HashMap<String, JSONObject>()
    private val hearts = HashSet<String>()

    init {
        val changes = response.ytAt("frameworkUpdates", "entityBatchUpdate")?.optJSONArray("mutations")
        for (change in changes.ytRows(1800)) {
            val payload = change.optJSONObject("payload") ?: continue
            payload.optJSONObject("commentEntityPayload")?.let {
                val key = it.text("key")
                if (key.isNotBlank()) entries[key] = it
            }
            payload.optJSONObject("engagementToolbarStateEntityPayload")?.let {
                val key = it.text("key")
                if (key.isNotBlank() && it.text("heartState") == "TOOLBAR_HEART_STATE_HEARTED")
                    hearts.add(key)
            }
        }
    }

    /** The public watch menu has ordered top/newest choices. Don't infer a
     * missing newest choice from translated labels or reverse the list. */
    fun order(): List<JSONObject> = rows.ytRows(8).firstNotNullOfOrNull {
        it.ytAt("commentsHeaderRenderer", "sortMenu", "sortFilterSubMenuRenderer")
            ?.optJSONArray("subMenuItems")
    }.ytRows(3).toList()

    fun threads(): Sequence<PublicThread> = rows.ytRows(260).mapNotNull { row ->
        val node = row.optJSONObject("commentThreadRenderer") ?: return@mapNotNull null
        val parent = comment(node, "") ?: return@mapNotNull null
        val block = node.ytAt("replies", "commentRepliesRenderer")
        val target = block?.text("targetId").orEmpty()
        val matches = target == "comment-replies-item-${parent.id}"
        val children = block?.optJSONArray("contents")?.takeIf { target.isEmpty() || matches }
        val replies = children.ytRows(21).mapNotNull { comment(it, parent.id) }.take(20).toList()
        val cursor = if (matches) children.replyCursor() else null
        PublicThread(parent, replies, target, cursor)
    }

    fun children(parent: String): List<Comment> =
        rows.ytRows(100).mapNotNull { comment(it, parent) }.toList()

    private fun comment(node: JSONObject, parent: String): Comment? {
        val view = node.ytAt("commentViewModel", "commentViewModel") ?: node.optJSONObject("commentViewModel")
        val legacy = node.ytAt("comment", "commentRenderer") ?: node.optJSONObject("commentRenderer")
        val result = when {
            view != null -> entity(view, parent)
            legacy != null -> classic(legacy, parent)
            else -> null
        } ?: return null
        if (!commentKey.matches(result.id) || result.body.isBlank() || result.id == parent) return null
        if (parent.isNotEmpty() && '.' in result.id && result.id.substringBefore('.') != parent) return null
        return result
    }

    private fun entity(view: JSONObject, parent: String): Comment? {
        val payload = entries[view.text("commentKey")] ?: return null
        val props = payload.optJSONObject("properties") ?: return null
        val id = props.text("commentId")
        if (view.text("commentId") != id || props.has("parentCommentId") &&
            props.text("parentCommentId") != parent) return null
        if (props.has("replyLevel") && (props.optInt("replyLevel") > 0) != parent.isNotBlank()) return null
        val author = payload.optJSONObject("author") ?: JSONObject()
        val tools = payload.optJSONObject("toolbar") ?: JSONObject()
        val likes = tools.text("likeCountA11y").asCount().takeIf { it > 0 }
            ?: tools.text("likeCountNotliked").ifBlank { tools.text("likeCountNotLiked") }.asCount()
        val replies = tools.text("replyCountA11y").asCount().takeIf { it > 0 }
            ?: tools.text("replyCount").asCount()
        return Comment(author.text("displayName").take(256), props.feedText("content").trim().take(10000),
            likes, replies, author.text("avatarThumbnailUrl").feedImage(), id, parent,
            author.text("channelId").asChannel(), author.optBoolean("isCreator"),
            view.has("pinnedText") || props.has("pinnedText") || props.optBoolean("isPinned"),
            view.text("toolbarStateKey").ifBlank { props.text("toolbarStateKey") } in hearts,
            props.commentTime())
    }

    private fun classic(item: JSONObject, parent: String): Comment? {
        if (item.has("parentCommentId") && item.text("parentCommentId") != parent) return null
        val owner = item.ytAt("authorEndpoint", "browseEndpoint")?.text("browseId").orEmpty()
        val heart = item.ytAt("actionButtons", "commentActionButtonsRenderer")?.has("creatorHeart") == true
        return Comment(item.feedText("authorText").take(256), item.feedText("contentText").trim().take(10000),
            item.optInt("likeCount", item.feedText("voteCount").asCount()).coerceAtLeast(0),
            item.optInt("replyCount").coerceAtLeast(0), item.optJSONObject("authorThumbnail").feedPhoto(),
            item.text("commentId"), parent, owner.asChannel(), item.optBoolean("authorIsChannelOwner"),
            item.has("pinnedCommentBadge"), heart, item.commentTime())
    }
}

private fun publicDiscussion(
    videoId: String, parent: String, language: String, restricted: Boolean, web: NativeChannelWeb,
    version: String, initial: List<Comment>, cursor: String?
) = CommentReplies(videoId, parent, language, restricted, initial, cursor) { token ->
    val doc = web.more(nextAction, version, token) ?: return@CommentReplies null
    val rows = doc.feedRows("comment-replies-item-$parent") ?: return@CommentReplies null
    val replies = PublicComments(doc, rows)
    CommentReplies.Batch(replies.children(parent), rows.replyCursor())
}

internal object NativeComment {
    suspend fun comments(
        url: String, newest: Boolean, count: Int, language: String, restricted: Boolean
    ): List<Comment>? = load(url, newest, count, language, restricted, ::publicFeedFetch)

    internal suspend fun load(
        url: String, newest: Boolean, count: Int, language: String, restricted: Boolean, fetch: NativeFeedFetch
    ): List<Comment>? = withContext(Dispatchers.Default) {
        val id = NativeYouTube.page(url)?.id ?: return@withContext null
        val web = NativeChannelWeb("$YT_WEB/watch?v=$id", language, restricted, fetch)
        val (version, initial) = web.start() ?: return@withContext null
        val section = initialThreads(initial, id) ?: return@withContext null
        val seen = HashSet<String>()
        suspend fun batch(token: String?, target: String): PublicComments? {
            if (token == null || !seen.add(token)) return null
            val response = web.more(nextAction, version, token) ?: return null
            val rows = response.feedRows(target) ?: return null
            return PublicComments(response, rows)
        }
        var result = if (section.ytRows(260).any { it.has("commentThreadRenderer") })
            PublicComments(initial, section) else batch(nextAction.cursor(section), SECTION) ?: return@withContext null
        val order = result.order()
        val pick = if (newest) 1 else 0
        if (order.size == 2 && !order[pick].optBoolean("selected")) {
            val choice = nextAction.token(order[pick].optJSONObject("serviceEndpoint"))
            result = batch(choice, SECTION) ?: return@withContext null
            val selected = result.order().indexOfFirst { it.optBoolean("selected") }
            if (selected >= 0 && selected != pick) return@withContext null
        } else if (newest && order.size != 2) return@withContext null

        val limit = count.coerceIn(1, 200)
        val roots = limit - limit / 4
        val threads = linkedMapOf<String, PublicThread>()
        var pages = 0
        while (true) {
            ensureActive()
            val before = threads.size
            for (thread in result.threads()) {
                threads.putIfAbsent(thread.parent.id, thread)
                if (threads.size >= roots) break
            }
            if (threads.size >= roots || before == threads.size || ++pages >= 12) break
            result = batch(nextAction.cursor(result.rows), SECTION) ?: break
        }
        if (threads.isEmpty()) return@withContext null

        // Avoid a per-comment request storm on videos with hundreds of threads.
        val comments = ArrayList<Comment>(limit)
        val known = threads.keys.toMutableSet()
        var remaining = limit / 4
        var requests = minOf(6, (limit + 19) / 20 + 1)
        for (thread in threads.values) {
            ensureActive()
            comments.add(thread.parent)
            val children = thread.replies.toMutableList()
            var cursor = thread.cursor?.takeUnless { it in seen }
            if (children.size < minOf(4, remaining) && cursor != null && requests > 0) {
                requests--
                val first = batch(cursor, thread.target)
                first?.children(thread.parent.id)?.let(children::addAll)
                cursor = first?.rows.replyCursor()?.takeUnless { it in seen }
            }
            if (cursor != null || children.size > minOf(4, remaining)) {
                thread.parent.discussion = publicDiscussion(id, thread.parent.id, language, restricted,
                    web, version, children, cursor)
            }
            if (remaining == 0) continue
            var used = 0
            for (reply in children) {
                if (remaining == 0 || used == 4) break
                if (!known.add(reply.id)) continue
                comments.add(reply)
                remaining--
                used++
            }
        }
        comments
    }
}
