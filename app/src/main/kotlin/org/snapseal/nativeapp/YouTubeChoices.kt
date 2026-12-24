package org.snapseal.nativeapp

/** Presentation is independent from stream identifiers, codecs, and persisted selections. */
internal data class FormatSection(val title: String, val options: List<Format>)

internal enum class QualityPreference(val height: Int = 0, val bitrate: Int = 0) {
    ORIGINAL_AUDIO, MP3_70(bitrate = 70), MP3_128(bitrate = 128), MP3_160(bitrate = 160),
    MP3_192(bitrate = 192), MP3_256(bitrate = 256), MP3_320(bitrate = 320),
    VIDEO_144(144), VIDEO_240(240), VIDEO_360(360), VIDEO_480(480), VIDEO_720(720),
    VIDEO_1080(1080), VIDEO_1440(1440), VIDEO_2160(2160), VIDEO_4320(4320);

    val sound get() = height == 0
    val convert get() = bitrate > 0

    fun title(language: String): String = when {
        this == ORIGINAL_AUDIO -> translateUi("Rápido", language)
        convert -> formatUi("MP3 clásico ({0}K)", language, bitrate.toString())
        height >= 2160 -> formatUi("Ultra HD ({0}p)", language, height.toString())
        height >= 720 -> formatUi("Alta calidad ({0}p)", language, height.toString())
        else -> formatUi("Rápido ({0}p)", language, height.toString())
    }

    companion object {
        val quick = listOf(ORIGINAL_AUDIO, MP3_320, VIDEO_360, VIDEO_720)
    }
}

private val Format.pixels get() = if (audio) 0 else label.substringBefore('p').toIntOrNull() ?: 0
private fun Format.originalAudio() = audio && !mp3 && conversion.isBlank()

internal class YouTubeChoices(private val options: List<Format>) {
    private val songs = options.filter { it.audio }
    private val videos = options.filterNot { it.audio }
    private val fast = songs.firstOrNull { it.originalAudio() && it.label == "M4A · 128 kbps" }
        ?: songs.firstOrNull { it.originalAudio() && it.label.startsWith("M4A") }
        ?: songs.firstOrNull { it.originalAudio() }
    private val mp3 = songs.filter { it.mp3 }.sortedBy { it.bitrate }
    private val primaryAudio = listOfNotNull(fast) + mp3.filter { it.bitrate in setOf(70, 128, 160, 320) }
    private val primaryVideo = videos.filter { it.pixels > 0 && !it.label.endsWith("Sin audio") }
        .sortedWith(compareBy<Format> { it.pixels }.thenByDescending { it.label.endsWith("MP4") })
        .distinctBy { it.pixels }

    fun match(preference: QualityPreference): Format? = when {
        preference == QualityPreference.ORIGINAL_AUDIO -> fast
        preference.convert -> mp3.firstOrNull { it.bitrate == preference.bitrate }
        else -> primaryVideo.firstOrNull { it.pixels == preference.height }
    }

    fun sections(expanded: Boolean, selected: Format?): List<FormatSection> {
        val music: List<Format>
        val video: List<Format>
        if (expanded) {
            music = primaryAudio.ifEmpty { songs }
            video = primaryVideo.ifEmpty { videos }
        } else {
            fun sample(sound: Boolean, all: List<Format>): List<Format> {
                val first = QualityPreference.quick.filter { it.sound == sound }.mapNotNull(::match)
                val ordered = if (sound) listOfNotNull(fast, mp3.lastOrNull()) else
                    primaryVideo.sortedBy { kotlin.math.abs(it.pixels - 540) }
                val pair = (first + ordered + all).distinct().take(2)
                val result = if (selected != null && selected in all && selected !in pair)
                    pair.dropLast(1) + selected else pair
                return if (sound) result else result.sortedBy { it.pixels }
            }
            music = sample(true, songs)
            video = sample(false, videos)
        }
        return buildList {
            if (music.isNotEmpty()) add(FormatSection("Música", music))
            if (video.isNotEmpty()) add(FormatSection("Video", video))
            if (expanded) {
                val others = options - (music + video).toSet()
                if (others.isNotEmpty()) add(FormatSection("Otros formatos", others))
            }
        }
    }

    /** Keep the exact codec and encoding rate visible in the full picker. */
    fun presentation(item: Format, info: FormatDetails, language: String): Pair<String, FormatDetails> {
        fun text(value: String) = translateUi(value, language)
        fun title(value: String, number: Int) = formatUi(value, language, number.toString())
        if (item == fast) return text("Rápido") to info.copy(info = item.label)
        if (item.mp3 && item in primaryAudio) {
            val badge = when (item.bitrate) {
                70 -> text("Baja")
                320 -> text("Lento")
                else -> ""
            }
            val description = when (item.bitrate) {
                70 -> text("Ahorra espacio para voz y podcasts.")
                128 -> text("Para escuchar en el móvil.")
                160 -> text("Para música y auriculares.")
                else -> text("Conversión a 320 kbps. La calidad depende del original.")
            }
            return title("MP3 clásico ({0}K)", item.bitrate) to info.copy(badge = badge, info = description)
        }
        if (item in primaryVideo) {
            val height = item.pixels
            val template = when {
                height >= 2160 -> "Ultra HD ({0}p)"
                height >= 720 -> "Alta calidad ({0}p)"
                else -> "Rápido ({0}p)"
            }
            val detail = listOf(item.label.substringAfter(" · ", ""), info.info)
                .filter(String::isNotBlank).joinToString(" · ")
            return title(template, height) to info.copy(badge = if (height <= 144) text("Baja") else info.badge,
                info = detail)
        }
        return item.label to info
    }
}
