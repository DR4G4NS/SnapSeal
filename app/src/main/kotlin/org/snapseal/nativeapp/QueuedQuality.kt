package org.snapseal.nativeapp

/** A confirmed quality preference has a separate, durable namespace. It is never an
 * extractor selector. The queue must resolve the exact preference before calling save. */
private const val prefix = "snapseal:quality:"
internal val Format.queuedPreference get() = selector.startsWith(prefix)

internal fun QualityPreference.bytes(sizes: YouTubePreview): Long = when {
    this == QualityPreference.ORIGINAL_AUDIO -> sizes.audioBytes
    convert -> sizes.mp3Bytes * bitrate / 320L
    else -> sizes.videoBytes[height] ?: 0
}

internal fun YouTubePreview.preferences(conversion: Boolean) = QualityPreference.entries.filter {
    (conversion || !it.convert) && it.bytes(this) > 0
}

/** Before a response, this is a preference with an unknown size. A partial table
 * can rule out an option, but only the final table can authorize a download. */
internal fun QualityPreference.request(sizes: YouTubePreview?, language: String): Format? {
    val estimate = if (sizes == null) 0L else bytes(sizes).takeIf { it > 0L } ?: return null
    return Format(title(language), prefix + name, sound, estimate, mp3 = convert, bitrate = if (convert) bitrate else 192)
}

internal suspend fun Transfer.confirmQuality(engine: Engine): Transfer {
    val data = engine.inspect(url)
    if (data.canExpandFormats) {
        val requested = preference() ?: error("Esa calidad no está disponible. Elige otra opción.")
        if (YouTubeChoices(data.formats + data.additional).match(requested) == null)
            return resolveQuality(engine.inspectMore(url, 0))
    }
    return resolveQuality(data)
}

private fun Transfer.preference() = QualityPreference.entries.singleOrNull {
    prefix + it.name == format.selector && it.sound == format.audio && it.convert == format.mp3 &&
        (!it.convert || it.bitrate == format.bitrate)
}

internal fun Transfer.resolveQuality(data: Media): Transfer {
    require(format.queuedPreference && !privateDownload && format.playlistIndex == 0 &&
        format.pageSource.isBlank() && NativeYouTube.supports(url))
    require(data.clip.url == url && data.clip.itemIndex == 0 && data.parts.isEmpty())
    check(!data.clip.live) { "Las emisiones en directo no se pueden descargar." }
    val type = preference()
    val table = YouTubeChoices((data.formats + data.additional).distinctBy { it.label })
    val choice = type?.let(table::match) ?: error("Esa calidad no está disponible. Elige otra opción.")
    check(!choice.queuedPreference && choice.selector.isNotBlank())
    return copy(format = choice, title = if (automaticName) fileTitle(data.clip.title) else title, automaticName = false)
}
