package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject

private val kwaiVideo = Regex("""(?:^|[,{])\s*"?contentUrl"?\s*:\s*"""")
private val kwaiBlocked = Regex("""(?i)(?:^|[,{])\s*"?(?:noDownload|isPrivate|paywall|loginRequired|hasDrm)"?\s*:\s*(?:true|1)\b""")

/** Some public Nuxt documents contain a plain JSON string for the structured video's contentUrl.
 * Read only this literal, never evaluate JavaScript, aliases or a CDN manifest expression. */
private fun contentLiteral(source: String, start: Int): String? {
    var escaped = false
    for (i in start + 1 until minOf(source.length, start + 10_000)) {
        val current = source[i]
        if (escaped) escaped = false
        else if (current == '\\') escaped = true
        else if (current == '"') {
            if (source.substring(i + 1, minOf(source.length, i + 24)).trimStart().firstOrNull() !in listOf(',', '}'))
                return null
            return try { JSONArray("[" + source.substring(start, i + 1) + "]").optString(0) }
            catch (_: Exception) { null }
        }
    }
    return null
}

internal fun SocialPage.kwai(): JSONObject? {
    val gallery = selected.firstOrNull { it.has("galleryInfo") }
    if (gallery != null) {
        val info = gallery.optJSONObject("galleryInfo")
        socialGuard(gallery)
        socialGuard(info)
        imageSet(info?.optJSONArray("galleryPictures"), gallery.socialValue("caption", "title"),
            gallery.socialValue("userName", "authorName")) { it.optJSONArray("pictureCdnUrls") }
    }
    val row = records("photoUrl", "mainMvUrls", "contentUrl", "playUrl").firstNotNullOfOrNull { raw ->
        socialFind(raw) { item ->
            item.socialValue("photoId", "photo_id", "id") == post.id &&
                listOf("photoUrl", "mainMvUrls", "contentUrl", "playUrl").any(item::has)
        }
    }
    val result = SocialVideo(this)
    result.author = post.author
    if (row != null) {
        socialGuard(row)
        result.title = row.socialValue("caption", "title")
        result.image = row.socialValue("coverUrl", "poster")
        result.seconds = row.socialSeconds("durationSeconds", "duration")
        val url = row.socialValue("contentUrl", "photoUrl", "playUrl").ifBlank {
            row.optJSONArray("mainMvUrls").items().firstNotNullOfOrNull { post.asset(it.socialValue("url")) }.orEmpty()
        }
        result.add("video", url, row.socialInt("width"), row.socialInt("height"))
        return result.json()
    }
    if (!identified) return null
    val urls = linkedSetOf<String>()
    for (script in scripts) {
        val source = script.data().trim()
        if (!source.startsWith("window.__NUXT__") || post.id !in source || source.length > 1_000_000) continue
        if (kwaiBlocked.containsMatchIn(source)) throw ProtectedMedia()
        for (match in kwaiVideo.findAll(source).take(8)) {
            val value = contentLiteral(source, match.range.last)
            post.asset(value)?.let(urls::add)
        }
    }
    result.add("content", urls.singleOrNull())
    return result.json()
}

internal fun SocialPage.odnoklassniki(): JSONObject? {
    for (node in document.select("[data-movie-id][data-options]")) {
        if (node.attr("data-movie-id") != post.id) continue
        val options = socialJson(node.attr("data-options").trim()) as? JSONObject ?: continue
        socialGuard(options)
        val parameters = options.nestedData("flashvars") ?: continue
        socialGuard(parameters)
        val data = parameters.nestedData("metadata") ?: continue
        socialGuard(data)
        val movie = data.optJSONObject("movie")
        socialGuard(movie)
        val id = movie.socialValue("id", "movieId")
        if (id.isNotEmpty() && id != post.id && data.socialValue("ownerMovieId") != post.id) continue
        val result = SocialVideo(this)
        result.title = movie.socialValue("title")
        result.author = data.optJSONObject("author").socialValue("name")
        result.image = movie.socialValue("poster")
        result.seconds = movie.socialSeconds("duration", "durationMs")
        val names = setOf("mobile", "lowest", "low", "sd", "hd", "full", "quad", "ultra")
        val videos = data.optJSONArray("videos").items().take(30)
        for (video in videos.sortedByDescending { names.indexOf(it.socialValue("name")) }) {
            socialGuard(video)
            val name = video.socialValue("name").takeIf { it in names } ?: "source"
            result.add(name, video.socialValue("url"), video.socialInt("width"), video.socialInt("height"))
        }
        result.add("stream", data.socialValue("hlsManifestUrl"), type = "hls")
        return result.json()
    }
    return null
}

private val vkDeclaration = Regex("""(?:\b(?:var|const|let)\s+playerParams\s*=|["']playerParams["']\s*:)\s*\{""")
private val vkQuality = Regex("""url(\d{2,4})""")

internal fun SocialPage.vkontakte(): JSONObject? {
    fun matches(row: JSONObject): Boolean {
        val media = row.socialValue("vid", "video_id", "id")
        val owner = row.socialValue("oid", "owner_id", "ownerId")
        val exact = media == post.id || (owner + "_" + media) == post.id ||
            identified && owner.isEmpty() && media == post.id.substringAfter('_')
        return exact && (row.has("hls") || row.keys().asSequence().any(vkQuality::matches))
    }
    val json = records("url360", "url480", "url720", "url1080", "hls").firstNotNullOfOrNull {
        socialFind(it, ::matches)
    }
    val player = json ?: scripts.asSequence().map { it.data() }
        .filter { post.id.substringAfter('_') in it && "playerParams" in it }
        .take(8).firstNotNullOfOrNull { raw ->
            vkDeclaration.findAll(raw).take(4).firstNotNullOfOrNull declaration@ { start ->
                val root = socialJson(raw, start.range.last) as? JSONObject ?: return@declaration null
                socialGuard(root)
                socialFind(root, ::matches)
            }
        } ?: return null
    socialGuard(player)
    val result = SocialVideo(this)
    result.title = player.socialValue("md_title", "title")
    result.author = player.socialValue("author", "author_name")
    result.image = player.socialValue("jpg", "poster", "thumb")
    result.seconds = player.socialSeconds("duration")
    for (name in player.keys().asSequence().filter(vkQuality::matches).take(20).sorted()) {
        result.add("progressive", player.socialValue(name), height = name.drop(3).toInt())
    }
    result.add("stream", player.socialValue("hls"), type = "hls")
    return result.json()
}
