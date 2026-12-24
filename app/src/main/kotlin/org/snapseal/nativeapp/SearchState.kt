package org.snapseal.nativeapp

/** Options that change the meaning of an already loaded discovery page. */
internal data class FeedPolicy(
    val language: String,
    val uiLanguage: String,
    val restricted: Boolean,
    val compatibility: Boolean
)

internal fun QueryFilters.permitsSuggestions(enabled: Boolean, restricted: Boolean) =
    provider == SearchProvider.YOUTUBE && enabled && !restricted

/** Only tabs backed by an in-app list own results. The web destinations
 * between Playlists and Channels never acquire a page or a background job. */
internal enum class SearchTab(val position: Int) {
    ALL(0), PLAYLISTS(1), CHANNELS(6), MUSIC(7), SOUNDCLOUD(8)
}

internal val QueryFilters.searchTab: SearchTab get() = when {
    provider == SearchProvider.SOUNDCLOUD -> SearchTab.SOUNDCLOUD
    category == Category.PLAYLIST -> SearchTab.PLAYLISTS
    category == Category.CHANNEL -> SearchTab.CHANNELS
    category == Category.MUSIC -> SearchTab.MUSIC
    else -> SearchTab.ALL
}

/** A multi-item page may legitimately repeat its URL with another itemIndex. */
internal class SearchPages(private val isCollection: (Clip) -> Boolean) {
    private val seen = HashSet<Pair<String, Int>>()
    private val collections = HashSet<Pair<String, Int>>()
    private val all = ArrayList<Clip>()
    private val tracks = ArrayList<Clip>()
    private var snapshot: List<Clip>? = null
    val items: List<Clip> get() = all
    val hasTracks get() = tracks.isNotEmpty()
    var downloadable = 0
        private set

    fun collection(clip: Clip) = clip.identity in collections

    // Callers can retain a playback queue even while more pages arrive or a search is replaced.
    fun playable(): List<Clip> = snapshot ?: tracks.toList().also { snapshot = it }

    fun append(page: List<Clip>): List<Clip> {
        val fresh = ArrayList<Clip>(page.size)
        for (clip in page) {
            val id = clip.identity
            if (!seen.add(id)) continue
            fresh.add(clip)
            all.add(clip)
            if (clip.playlist || isCollection(clip)) collections.add(id)
            else {
                tracks.add(clip)
                snapshot = null
                if (!clip.live) downloadable++
            }
        }
        return fresh
    }

    fun clear() {
        seen.clear()
        collections.clear()
        all.clear()
        tracks.clear()
        snapshot = null
        downloadable = 0
    }
}
