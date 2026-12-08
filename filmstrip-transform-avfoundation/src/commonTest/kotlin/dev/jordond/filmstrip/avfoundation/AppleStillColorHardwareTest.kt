package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.test.AppleStillSamples
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalForeignApi::class)
class AppleStillColorHardwareTest : AppleOverlayIccCase() {
  @Test
  fun `a described still lands at the shared srgb codes on an sdr export`() =
    runTest(timeout = TIMEOUT) {
      val misses = mutableListOf<String>()
      for (picture in ICC_TAGGED) {
        val output = TestScratch.directory + "filmstrip-apple-still-icc.mp4"
        val composition = compositionOf { image(ImageSource.ofBytes(picture.bytes), LENGTH) }
        val statuses =
          withContext(Dispatchers.Default) { filmstrip.export(composition, SDR, MediaSink.ofPath(output)).toList() }
        statuses.last().shouldBeInstanceOf<ExportStatus.Success>()
        val drawn = frameOf(output, LENGTH / 2)
        NSFileManager.defaultManager.removeItemAtPath(output, error = null)

        AppleStillSamples
          .missOrUnmeasured {
            val read = drawn.average(0.5f, 0.5f).inBufferCodes().map { it * FULL_SCALE }
            val colors = picture.srgbCodes()
            if (colors.none { color ->
                read.indices.all { abs(read[it] - color[it]) <= STILL_EXPORT_CODE_TOLERANCE }
              }
            ) {
              "the ${picture.name} still read $read in the buffer's codes, where its color is one of $colors"
            } else {
              null
            }
          }?.let(misses::add)
      }

      withClue(misses.joinToString("\n")) { misses.isEmpty().shouldBeTrue() }
    }

  private companion object {
    val LENGTH = 500.milliseconds
    const val STILL_EXPORT_CODE_TOLERANCE = CHANNEL_DRIFT
  }
}
