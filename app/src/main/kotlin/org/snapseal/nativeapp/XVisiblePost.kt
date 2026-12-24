package org.snapseal.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A post URL identifies the group. Only explicit attachment numbers can
 * identify its members. Never assign an index based on the DOM order. */
internal class XVisiblePost private constructor(
    val post: SocialPost,
    val videos: List<XVisibleVideo>,
    private val pictures: List<Clip>
) {
    val numbered get() = videos.any { it.post.slot != 0 }

    /** Reopening the picker still requires a fresh, unblocked player scan.
     * A post can change attachment without a change to its address. */
    fun sameSelection(other: XVisiblePost): Boolean {
        if (post != other.post || pictures != other.pictures || videos.size != other.videos.size) return false
        return videos.indices.all { index ->
            val a = videos[index]
            val b = other.videos[index]
            a.post == b.post && a.soleAttachment == b.soleAttachment && a.clip == b.clip &&
                a.sources.isNotEmpty() && a.sources == b.sources &&
                (a.replay?.samePlayer(b.replay) ?: (b.replay == null))
        }
    }

    companion object {
        fun single(video: XVisibleVideo) = XVisiblePost(video.post, listOf(video), emptyList())

        fun from(post: SocialPost, sources: BrowserSources): XVisiblePost? {
            if (sources.blocked || post.site != SocialSite.X || post.photo || post != xPermalink(post.url)) return null
            if (sources.renderedPage != null && !post.samePost(xPermalink(sources.renderedPage))) return null
            val videos = sources.media.mapNotNull { it.xVideo }.filter { video ->
                post.samePost(video.post) && !video.post.photo && (post.slot == 0 || video.post.slot == post.slot)
            }.sortedBy { it.post.slot }
            if (videos.size !in 1..4 || videos.any { it.sources.isEmpty() }) return null
            if (videos.size > 1) {
                val positions = videos.map { it.post.slot }
                if (positions.any { it !in 1..4 } || positions.distinct().size != videos.size) return null
                // Two elements can render the same player. Ambiguous labels cannot
                // produce two independent queue entries for the same source.
                val identities = videos.map { it.sources.first().key }
                if (identities.distinct().size != videos.size) return null
            }
            val pictures = if (post.slot != 0) emptyList() else sources.pictures.filter {
                post.samePost(xPermalink(it.url)) && it.cover.startsWith("https://pbs.twimg.com/media/")
            }.take(4)
            return XVisiblePost(post, videos, pictures)
        }
    }

    suspend fun resolve(convert: Boolean, restricted: Boolean): Media? = withContext(Dispatchers.IO) {
        val doc = if (videos.size == 1) {
            videos.single().document() ?: return@withContext null
        } else {
            val entries = JSONArray()
            for (video in videos) {
                val item = video.document()?.optJSONArray("entries")?.optJSONObject(0) ?: return@withContext null
                if (item.optInt("playlist_index") != video.post.slot) return@withContext null
                entries.put(item)
            }
            JSONObject().put("_type", "multi_video").put("entries", entries)
        }
        val manifests = NativeManifests { source ->
            val owner = videos.singleOrNull { video ->
                video.sources.any { it.playlist && it.url == source.url }
            } ?: return@NativeManifests emptyList()
            owner.expand(source)
        }
        val result = NativeResolver(convert, restricted, manifests = manifests)
            .normalize(post.url, doc, "native-social", post.slot) ?: return@withContext null
        if (pictures.isEmpty()) result else result.copy(photos = pictures)
    }
}

internal fun MainActivity.chooseVisiblePost(post: XVisiblePost) {
    choose(post.post.url, audio = false, ready = null, itemIndex = post.post.slot) { _, _, _ ->
        app.engine.inspectVisiblePost(post)
    }
}
