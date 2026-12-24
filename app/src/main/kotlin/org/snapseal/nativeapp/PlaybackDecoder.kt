package org.snapseal.nativeapp

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer

/** Keep the platform's preferred hardware decoder. If it cannot initialize for
 * a supported profile or frame size, try the next decoder installed by Android.
 * No source change, second extraction or additional network request is needed. */
@OptIn(UnstableApi::class)
internal fun Context.playerBuilder(): ExoPlayer.Builder {
    val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true)
    return ExoPlayer.Builder(this, renderers)
}
