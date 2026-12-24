package org.snapseal.nativeapp

import java.net.URI

/** Public shortcuts. Text-only references are loaded separately by ReferenceCatalog. */
data class Site(
    val name: String,
    val domain: String,
    val icon: Int = R.drawable.ic_world,
    val url: String = "https://$domain/",
    val category: String = "Vídeo",
    val aliases: List<String> = emptyList(),
    val extractor: String = "generic"
) {
    fun matchesHost(host: String): Boolean = (aliases + domain).any {
        host == it || host.endsWith(".$it")
    }

    fun matchesText(text: String) = text.isBlank() ||
        (listOf(name, domain, category) + aliases).any { it.contains(text.trim(), ignoreCase = true) }
}

internal val Site.international: String? get() = when (name) {
    "Youku" -> "https://www.youku.tv/"
    "iQIYI" -> "https://www.iq.com/"
    else -> null
}

val sites = listOf(
    Site("Instagram", "www.instagram.com", R.drawable.instagram, "https://www.instagram.com/",
        "Social", listOf("instagram.com", "ig.me", "cdninstagram.com"), "Instagram"),
    Site("Facebook", "m.facebook.com", R.drawable.facebook, "https://m.facebook.com/",
        "Social", listOf("facebook.com", "fb.watch", "fb.com", "fbcdn.net"), "Facebook"),
    Site("TikTok", "www.tiktok.com", R.drawable.tiktok, "https://www.tiktok.com/explore",
        "Social", listOf("tiktok.com", "tt.site", "musical.ly", "share.musemuse.cn"), "TikTok"),
    Site("YouTube", "m.youtube.com", R.drawable.youtube, "https://m.youtube.com/",
        "Vídeo", listOf("youtube.com", "youtu.be", "youtube-nocookie.com"), "Youtube"),
    Site("Vimeo", "vimeo.com", R.drawable.site_vimeo, "https://vimeo.com/",
        "Vídeo", listOf("player.vimeo.com"), "Vimeo"),
    Site("SoundCloud", "soundcloud.com", R.drawable.site_soundcloud, "https://soundcloud.com/",
        "Música", listOf("on.soundcloud.com"), "Soundcloud"),
    Site("Dailymotion", "www.dailymotion.com", R.drawable.site_dailymotion, "https://www.dailymotion.com/",
        "Vídeo", listOf("dailymotion.com", "dai.ly"), "Dailymotion"),
    Site("X", "x.com", R.drawable.site_x, "https://x.com/",
        "Social", listOf("twitter.com", "mobile.twitter.com", "amp.twimg.com"), "Twitter"),
    Site("Instagram Reels", "www.instagram.com", R.drawable.instagram, "https://www.instagram.com/reels/",
        "Social", listOf("instagram.com"), "Instagram"),
    Site("YouTube Music", "music.youtube.com", R.drawable.site_ytmusic, "https://music.youtube.com/",
        "Música", emptyList(), "Youtube"),
    Site("YouTube Shorts", "www.youtube.com", R.drawable.site_shorts, "https://www.youtube.com/shorts/",
        "Vídeo", listOf("youtube.com"), "Youtube"),
    Site("Threads", "www.threads.com", R.drawable.site_threads, "https://www.threads.com/",
        "Social", listOf("threads.com", "threads.net"), "generic"),
    Site("Kwai", "www.kwai.com", R.drawable.site_kwai, "https://www.kwai.com/",
        "Social", listOf("kwai.com", "kwai-video.com", "kwai-pro.com", "kwaiapps.com"), "generic"),
    Site("SnackVideo", "www.snackvideo.com", R.drawable.site_snack, "https://www.snackvideo.com/",
        "Social", listOf("snackvideo.com"), "generic"),
    Site("Snapchat", "www.snapchat.com", R.drawable.site_snapchat, "https://www.snapchat.com/spotlight",
        "Social", listOf("snapchat.com", "lens.snapchat.com", "click.snapchat.com"), "SnapchatSpotlight"),
    Site("Bluesky", "bsky.app", R.drawable.site_bluesky, "https://bsky.app/",
        "Social", emptyList(), "Bluesky"),
    Site("Reddit", "www.reddit.com", R.drawable.site_reddit, "https://www.reddit.com/",
        "Social", listOf("reddit.com", "embed.reddit.com", "redd.it", "v.redd.it", "i.redd.it", "preview.redd.it"), "Reddit"),
    Site("Pinterest", "www.pinterest.com", R.drawable.site_pinterest, "https://www.pinterest.com/",
        "Social", listOf("pinterest.com", "pin.it"), "Pinterest"),
    Site("VK", "vkvideo.ru", R.drawable.site_vk, "https://vkvideo.ru/",
        "Social", listOf("vk.com", "vk.ru"), "VK"),
    Site("Odnoklassniki", "ok.ru", R.drawable.site_ok, "https://ok.ru/",
        "Social", listOf("odnoklassniki.ru"), "Odnoklassniki"),
    Site("Palco MP3", "www.palcomp3.com.br", R.drawable.site_palco, "https://www.palcomp3.com.br/",
        "Música", listOf("palcomp3.com.br", "palcomp3.com", "m.palcomp3.com"), "PalcoMP3"),
    Site("Anghami", "play.anghami.com", R.drawable.site_anghami, "https://play.anghami.com/explore",
        "Música", listOf("anghami.com"), "generic"),
    Site("Vevo", "www.vevo.com", R.drawable.site_vevo, "https://www.vevo.com/",
        "Música", listOf("vevo.com"), "Vevo"),
    Site("Google Drive", "drive.google.com", R.drawable.site_drive, "https://drive.google.com/",
        "Archivos", listOf("docs.google.com", "drive.usercontent.google.com"), "GoogleDrive"),
    Site("4shared", "www.4shared.com", R.drawable.site_4shared, "https://www.4shared.com/",
        "Archivos", listOf("4shared.com"), "generic"),
    Site("Funny or Die", "funnyordie.com", R.drawable.site_fod, "https://funnyordie.com/",
        "Vídeo", emptyList(), "generic"),
    Site("Youku", "www.youku.com", R.drawable.site_youku, "https://www.youku.com/",
        "Vídeo", listOf("youku.com", "youku.tv"), "Youku"),
    Site("Metatube", "www.metatube.com", R.drawable.site_metatube, "https://www.metatube.com/",
        "Vídeo", listOf("metatube.com"), "generic"),
    Site("iQIYI", "www.iqiyi.com", R.drawable.site_iqiyi, "https://www.iqiyi.com/",
        "Vídeo", listOf("iqiyi.com", "iq.com"), "Iqiyi"),
    Site("Tudou", "www.tudou.com", R.drawable.site_tudou, "https://www.tudou.com/",
        "Vídeo", listOf("tudou.com"), "Youku"),
    Site("ICC Cricket", "www.icc-cricket.com", R.drawable.site_icc, "https://www.icc-cricket.com/",
        "Deportes", listOf("icc-cricket.com"), "generic"),
    Site("Bola", "www.bola.com", R.drawable.site_bola, "https://www.bola.com/",
        "Deportes", listOf("bola.com"), "generic"),
    Site("MThai", "mthai.com", R.drawable.site_mthai, "https://mthai.com/",
        "Vídeo", listOf("video.mthai.com"), "generic"),
    Site("Twitch", "www.twitch.tv", R.drawable.site_twitch, "https://www.twitch.tv/",
        "Vídeo", listOf("twitch.tv"), "Twitch"),
    Site("Bandcamp", "bandcamp.com", R.drawable.site_bandcamp, "https://bandcamp.com/",
        "Música", emptyList(), "Bandcamp"),
    Site("Internet Archive", "archive.org", R.drawable.site_archive, "https://archive.org/",
        "Archivos", emptyList(), "archive.org"),
    Site("TED", "www.ted.com", R.drawable.site_ted, "https://www.ted.com/",
        "Vídeo", listOf("ted.com"), "Ted"),
    Site("PeerTube", "joinpeertube.org", R.drawable.site_peertube, "https://joinpeertube.org/",
        "Vídeo", listOf("peertube.tv", "framatube.org"), "PeerTube"),
    Site("Mixcloud", "www.mixcloud.com", R.drawable.site_mixcloud, "https://www.mixcloud.com/",
        "Música", listOf("mixcloud.com"), "Mixcloud"),
    Site("Shazam", "www.shazam.com", R.drawable.site_shazam, "https://www.shazam.com/",
        "Música", listOf("shazam.com"), "OpenMusic"),
    Site("Deezer", "www.deezer.com", R.drawable.site_deezer, "https://www.deezer.com/",
        "Música", listOf("deezer.com", "link.deezer.com"), "OpenMusic"),
    Site("Spotify", "open.spotify.com", R.drawable.site_spotify, "https://open.spotify.com/",
        "Música", listOf("spotify.com", "spotify.link"), "OpenMusic")
)
val socials = sites.take(4)

/** Prefer exact host/path matches for distinct shortcuts such as Reels and YouTube Music. */
fun siteForUrl(url: String): Site? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val path = uri.path.orEmpty().trimEnd('/')
    val candidates = sites.filter { it.matchesHost(host) }
    return candidates.firstOrNull {
        val route = it.url.substringAfter(it.domain).trimEnd('/')
        route.isNotEmpty() && (path == route || path.startsWith("$route/") ||
            route == "/reels" && path.startsWith("/reel/"))
    } ?: candidates.firstOrNull { it.domain == host && it.url.substringAfter(host).trim('/') == "" }
        ?: candidates.firstOrNull()
}
