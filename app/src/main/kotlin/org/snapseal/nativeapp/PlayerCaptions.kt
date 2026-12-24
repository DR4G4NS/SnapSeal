package org.snapseal.nativeapp

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Kept on one queue entry. Switching tracks or disabling subtitles keeps
 * the user's choice available without storing a path or requesting a grant
 * beyond the one the Android document picker has already provided. */
internal class SubtitleFile(val track: PlayerCaption, var enabled: Boolean = true)

@OptIn(UnstableApi::class)
internal fun subtitleFileMime(name: String, declared: String?): String? =
    when (name.substringAfterLast('.', "").trim().lowercase()) {
        "vtt" -> MimeTypes.TEXT_VTT
        "srt" -> MimeTypes.APPLICATION_SUBRIP
        "ssa", "ass" -> MimeTypes.TEXT_SSA
        "ttml", "dfxp" -> MimeTypes.APPLICATION_TTML
        else -> when (declared?.substringBefore(';')?.trim()?.lowercase()) {
            MimeTypes.TEXT_VTT -> MimeTypes.TEXT_VTT
            MimeTypes.APPLICATION_SUBRIP, "text/srt", "text/x-srt" -> MimeTypes.APPLICATION_SUBRIP
            MimeTypes.TEXT_SSA, "text/x-ass" -> MimeTypes.TEXT_SSA
            MimeTypes.APPLICATION_TTML -> MimeTypes.APPLICATION_TTML
            else -> null
        }
    }

internal suspend fun Context.readPlayerCaption(uri: Uri): PlayerCaption? = withContext(Dispatchers.IO) {
    if (uri.scheme != "content" || uri.authority.isNullOrBlank()) return@withContext null
    val name = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull().orEmpty().trim().ifBlank { uri.lastPathSegment?.substringAfterLast('/').orEmpty() }
    val declared = runCatching { contentResolver.getType(uri) }.getOrNull()
    val mime = subtitleFileMime(name, declared) ?: return@withContext null
    // Reject missing, empty or binary documents before swapping the source.
    // Keep the UTF-16 BOM exception for subtitles exported by Windows.
    val readable = runCatching {
        contentResolver.openInputStream(uri)?.use { stream ->
            val sample = ByteArray(512)
            val n = stream.read(sample)
            val unicode = n >= 2 && (sample[0] == (-1).toByte() && sample[1] == (-2).toByte() ||
                sample[0] == (-2).toByte() && sample[1] == (-1).toByte())
            n > 0 && (unicode || (0 until n).none { sample[it] == 0.toByte() })
        }
    }.getOrNull()
    if (readable != true) return@withContext null
    PlayerCaption(uri, name.ifBlank { uiText("Subtítulos") }, null, mime)
}

internal fun PlayerScreen.openCaptions(uri: Uri) {
    val owner = selected
    scope.launch {
        val caption = activity.readPlayerCaption(uri)
        if (svc.current !== owner || svc.audioOnly || svc.loading) return@launch
        if (caption == null) activity.message("Selecciona un archivo SRT, VTT, ASS, SSA o TTML.")
        else svc.changeSource(caption = caption)
    }
}

/** A missing local content URI has no HTTP DataSpec in the player's error.
 * Match only the load error for the attached caption, by exception identity.
 * This listener neither stores nor sends any activity or network history. */
@OptIn(UnstableApi::class)
internal class CaptionLoads(private val service: PlaybackService) : AnalyticsListener {
    private var failure: IOException? = null

    override fun onLoadError(
        eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean
    ) {
        if (!wasCanceled && loadEventInfo.dataSpec.uri == service.attachedCaption?.uri) failure = error
    }

    fun reset() { failure = null }

    fun failed(error: Throwable): Boolean {
        val recorded = failure ?: return false
        return generateSequence(error) { it.cause }.take(8).any { it === recorded }
    }
}
