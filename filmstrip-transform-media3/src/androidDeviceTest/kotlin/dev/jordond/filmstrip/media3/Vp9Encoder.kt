package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.media3.internal.encoderCapabilities
import org.junit.Assume.assumeTrue

internal const val NO_VP9_ENCODER = "this device lists no VP9 encoder, the API 30 emulator image has only the decoder"

internal fun deviceHasVp9Encoder(): Boolean = encoderCapabilities().video.any { it.codec == VideoCodec.Vp9 }

internal fun assumeVp9Encoder() = assumeTrue(NO_VP9_ENCODER, deviceHasVp9Encoder())
