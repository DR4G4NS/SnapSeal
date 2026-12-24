package org.snapseal.nativeapp

import java.util.Locale

/** An extractor may return, for example, es, es-419, es_MX or es-orig.
 * Match the whole tag first and only then relax the region or source suffix. */
internal fun <T> List<T>.forPlaybackLanguage(requested: String?, code: (T) -> String?): T? {
    fun key(tag: String?): String {
        val raw = tag?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-').orEmpty()
        return when (raw.substringBefore('-')) {
            "iw" -> "he" + raw.drop(2)
            "in" -> "id" + raw.drop(2)
            "ji" -> "yi" + raw.drop(2)
            else -> raw
        }
    }
    val tag = key(requested)
    val base = tag.substringBefore('-')
    if (base.isBlank() || base == "und") return null
    return firstOrNull { key(code(it)) == tag }
        ?: firstOrNull { key(code(it)).substringBefore('-') == base }
}

internal fun Media.rebindAudio(selected: AudioTrack?, quality: VideoVariant?): AudioTrack? {
    if (selected == null) return null
    val offered = playableAudio(quality)
    return if (selected in offered) selected else offered.forPlaybackLanguage(selected.language) { it.language }
}

internal fun List<Subtitle>.preferredCaption(language: String?): Subtitle? =
    filterNot { it.auto }.forPlaybackLanguage(language) { it.language }
        ?: forPlaybackLanguage(language) { it.language }

internal fun List<Subtitle>.matchingCaption(previous: Subtitle): Subtitle? =
    firstOrNull { it.language == previous.language && it.auto == previous.auto }
