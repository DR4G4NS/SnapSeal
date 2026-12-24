package org.snapseal.nativeapp

import kotlin.math.roundToInt

internal enum class VaultRate(val speed: Float) {
    HALF(.5f), THREE_QUARTERS(.75f), NORMAL(1f), ONE_AND_QUARTER(1.25f), ONE_AND_HALF(1.5f), DOUBLE(2f);

    fun label(language: String): String {
        val number = speed.toString().removeSuffix(".0")
        return (if (language == "en") number else number.replace('.', ',')) + "×"
    }
}

/** A nonzero MediaPlayer playback speed can start a paused decoder. Keep the
 * choice in this session and only write parameters after explicit playback.
 * A hold is temporary, including across a pause, cancellation or decoder swap.
 */
internal class VaultRateSession(private val write: (Float) -> Boolean) {
    var chosen = VaultRate.NORMAL
        private set
    private var applied = VaultRate.NORMAL
    private var holding = false

    fun newDecoder() {
        applied = VaultRate.NORMAL
        holding = false
    }

    fun choose(rate: VaultRate, playing: Boolean): Boolean {
        if (playing && !applyRate(rate)) return false
        chosen = rate
        holding = false
        return true
    }

    fun hold(playing: Boolean): Boolean {
        if (!playing || !applyRate(VaultRate.DOUBLE)) return false
        holding = true
        return true
    }

    fun release(playing: Boolean): Boolean {
        if (!holding) return true
        holding = false
        return !playing || onPlay()
    }

    fun onPlay(): Boolean {
        holding = false
        if (applyRate(chosen)) return true
        // A device may reject a rate for one codec. Keep the UI honest and
        // continue at the decoder's last accepted rate.
        chosen = applied
        return false
    }

    private fun applyRate(rate: VaultRate): Boolean {
        if (rate == applied) return true
        if (!write(rate.speed)) return false
        applied = rate
        return true
    }
}

internal enum class VaultAspect(val label: String) {
    FIT("Ajustar"), WIDTH("Ajustar al ancho"), HEIGHT("Ajustar al alto"), ORIGINAL("Original"),
    CROP("Rellenar"), STRETCH("Estirar");

    fun next() = entries[(ordinal + 1) % entries.size]

    /** Use physical pixels for original size. Clipping is confined to the
     * secure display panel and never modifies the encoded dimensions.
     */
    fun size(width: Int, height: Int, videoWidth: Int, videoHeight: Int): Pair<Int, Int>? {
        if (minOf(width, height, videoWidth, videoHeight) <= 0) return null
        val x = width.toDouble() / videoWidth
        val y = height.toDouble() / videoHeight
        val scale = when (this) {
            FIT -> minOf(x, y)
            WIDTH -> x
            HEIGHT -> y
            ORIGINAL -> 1.0
            CROP -> maxOf(x, y)
            STRETCH -> return width to height
        }
        return (videoWidth * scale).roundToInt().coerceAtLeast(1) to
            (videoHeight * scale).roundToInt().coerceAtLeast(1)
    }
}
