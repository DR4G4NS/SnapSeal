package org.snapseal.nativeapp

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.documentfile.provider.DocumentFile
import java.io.Closeable
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A silent, two-second H.264 clip made entirely from synthetic grey frames.
 * No camera, microphone, shared files, app session, or network is involved. */
private fun silentStatusVideo(file: File) {
    val mime = MediaFormat.MIMETYPE_VIDEO_AVC
    val width = 176
    val height = 144
    val fps = 8
    val frameSize = width * height
    val format = MediaFormat.createVideoFormat(mime, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }
    val codec = MediaCodec.createEncoderByType(mime)
    val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var track = -1
    var started = false
    try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        started = true
        val info = MediaCodec.BufferInfo()
        val buffer = ByteArray(frameSize * 3 / 2) { 128.toByte() }
        var frame = 0
        var sentEnd = false
        var done = false
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!done) {
            check(SystemClock.elapsedRealtime() < deadline) { "El codificador local no terminó la muestra." }
            if (!sentEnd) {
                val input = codec.dequeueInputBuffer(5_000)
                if (input >= 0) {
                    val time = frame * 1_000_000L / fps
                    if (frame == fps * 2) {
                        codec.queueInputBuffer(input, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sentEnd = true
                    } else {
                        buffer.fill((42 + frame * 10).toByte(), 0, frameSize)
                        checkNotNull(codec.getInputBuffer(input)).apply { clear(); put(buffer) }
                        codec.queueInputBuffer(input, 0, buffer.size, time, 0)
                        frame++
                    }
                }
            }
            val output = codec.dequeueOutputBuffer(info, 5_000)
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (output >= 0) {
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val bytes = checkNotNull(codec.getOutputBuffer(output))
                        bytes.position(info.offset)
                        bytes.limit(info.offset + info.size)
                        muxer.writeSampleData(track, bytes, info)
                    }
                    done = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                } finally {
                    codec.releaseOutputBuffer(output, false)
                }
            }
        }
        check(track >= 0)
        muxer.stop()
    } finally {
        if (started) runCatching { codec.stop() }
        codec.release()
        muxer.release()
    }
}

internal class StatusFixture(private val context: Context) : StatusAccess, Closeable {
    private val token = UUID.randomUUID().toString()
    private val parent = File(context.cacheDir, "sharing").canonicalFile
    private val root = File(parent, "states-$token").canonicalFile
    private val preferenceName = "status-fixture-$token"
    private val prefs = context.getSharedPreferences(preferenceName, Context.MODE_PRIVATE)
    private val downloaded = mutableListOf<Transfer>()
    private val allowed = booleanArrayOf(true, true)
    private var watcher: ((Boolean) -> Unit)? = null
    val attempts = mutableListOf<String>()
    var failOnce = ""
    var scans = 0
        private set
    val metadata get() = prefs.all

    init {
        check(root.parentFile == parent && !root.exists() && root.mkdirs())
    }

    private fun media(business: Boolean) = File(root, if (business) "business/Media" else "personal/Media")
    private fun statuses(business: Boolean) = File(media(business), ".Statuses")
    fun original(name: String, business: Boolean = false) = File(statuses(business), name)
    private fun uri(file: File) = FileProvider.getUriForFile(context, "${context.packageName}.apk", file)

    private fun png(file: File) {
        val artwork = createBitmap(88, 70)
        try {
            artwork.eraseColor(0xffa3d7eb.toInt())
            file.outputStream().use { check(artwork.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { artwork.recycle() }
    }

    fun create(video: Boolean = true) {
        check(statuses(false).mkdirs() && statuses(true).mkdirs())
        png(original("Descargar.png"))
        png(original("Trabajo.png", true))
        png(original(".oculta.png"))
        png(File(media(false), "fuera.png"))
        val subfolder = File(statuses(false), "interno").apply { check(mkdir()) }
        png(File(subfolder, "ignorar.png"))
        original("vacío.png").writeBytes(byteArrayOf())
        original("notas.txt").writeText("synthetic")
        if (video) silentStatusVideo(original("Película.mp4"))
    }

    private fun marks(business: Boolean) = StatusCopies(prefs, business)
    override fun linked(business: Boolean) = allowed[if (business) 1 else 0]
    override fun saved(business: Boolean) = marks(business).index(downloaded)
    override suspend fun read(business: Boolean): List<Transfer> {
        check(linked(business))
        scans++
        return statusItems(DocumentFile.fromFile(media(business))).map {
            it.copy(uri = uri(original(it.localName, business)).toString())
        }
    }

    override suspend fun save(business: Boolean, items: List<Transfer>, progress: (Int) -> Unit) {
        for ((position, original) in items.withIndex()) {
            progress(position)
            attempts += original.id
            if (failOnce == original.id) {
                failOnce = ""
                continue
            }
            val result = withContext(Dispatchers.IO) {
                // Exercise the same transfer and verification code with a private cache sink.
                context.copySharedContent(original, "fixture") { name, _, _, expected, stream ->
                    val file = File(root, "copy-${UUID.randomUUID()}-$name").canonicalFile
                    check(file.parentFile == root && file.createNewFile())
                    val proof = stream().use { input -> file.outputStream().use { input.measureCopy(expected, it) } }
                    val destination = uri(file)
                    context.contentResolver.verifyCopy(destination, proof)
                    PublishedCopy(destination, proof)
                }
            }
            downloaded += result
            marks(business).remember(original, result)
        }
    }
    override fun unlink(business: Boolean) {
        allowed[if (business) 1 else 0] = false
        watcher?.invoke(business)
    }
    override fun observe(change: (Boolean) -> Unit): () -> Unit {
        watcher = change
        return { watcher = null }
    }

    override fun close() {
        context.deleteSharedPreferences(preferenceName)
        if (root.parentFile == parent && root.name == "states-$token") root.deleteRecursively()
    }
}
