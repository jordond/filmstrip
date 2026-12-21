package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.ffmpeg.support.vp9AlphaClip
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.geometry.blendOverFill
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeInRange
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class FfmpegLibvpxAlphaPreviewMediaTest : FfmpegPreviewCase() {
  @Test
  fun `a preview readback of a half transparent vp9 clip reads the shared blend`() =
    runTest(timeout = TIMEOUT) {
      val opaque = centre(255)
      val clear = centre(0)
      val half = centre(128)

      for (channel in 0 until RGB) {
        val expected = blendOverFill(opaque[channel], 128, clear[channel])
        withClue("channel $channel read ${half[channel]}, expected $expected") {
          half[channel] shouldBeInRange (expected - TOLERANCE)..(expected + TOLERANCE)
        }
      }
    }

  private suspend fun centre(alpha: Int): IntArray {
    val clip = vp9AlphaClip(SIDE, SIDE, 200, 40, 40, alpha)
    val composition =
      compositionOf {
        clip(MediaSource.ofPath(clip.absolutePath))
        fill(Fill.Solid(SOLID))
      }
    val stream = open(composition, AT)
    return try {
      val size = stream.size
      val bytes = checkNotNull(stream.next()) { "The preview delivered no frame." }
      val offset = ((size.height / 2) * size.width + size.width / 2) * CHANNELS
      IntArray(RGB) { bytes[offset + it].toInt() and 0xFF }
    } finally {
      stream.close()
    }
  }

  private companion object {
    const val SIDE = 64
    const val RGB = 3
    const val TOLERANCE = 2
    val AT = 300.milliseconds
    val SOLID = ArgbColor(0xFF3060A0)
  }
}
