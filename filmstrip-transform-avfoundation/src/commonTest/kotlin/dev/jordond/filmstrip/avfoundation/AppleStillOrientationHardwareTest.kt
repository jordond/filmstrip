package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.test.AnimatedGifs
import dev.jordond.filmstrip.test.AnimatedPictures
import dev.jordond.filmstrip.test.AnimatedPictures.Op
import dev.jordond.filmstrip.test.OrientedPictures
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
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleStillOrientationHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a jpeg still shows upright at every exif tag`() =
    runTest(timeout = 5.seconds * 60) {
      val jpeg = quarteredJpeg()
      for (orientation in PictureOrientation.entries) {
        val output = TestScratch.directory + "filmstrip-apple-still-tag-${orientation.exif}.mp4"
        val composition =
          compositionOf { image(ImageSource.ofBytes(OrientedPictures.taggedJpeg(jpeg, orientation.exif)), LENGTH) }
        val statuses =
          withContext(Dispatchers.Default) { filmstrip.export(composition, SPEC, MediaSink.ofPath(output)).toList() }
        statuses.last().shouldBeInstanceOf<ExportStatus.Success>()
        val frame = frameOf(output, LENGTH / 2)
        NSFileManager.defaultManager.removeItemAtPath(output, error = null)

        val shown = orientation.orientedSize(QUARTERED_SIZE)
        for ((fx, fy) in listOf(NEAR to NEAR, FAR to NEAR, NEAR to FAR, FAR to FAR)) {
          val source = orientation.sourceOf((fx * shown.width).toInt(), (fy * shown.height).toInt(), shown)
          val quadrant =
            (if (source.y >= QUARTERED_SIZE.height / 2) 2 else 0) + (if (source.x >= QUARTERED_SIZE.width / 2) 1 else 0)
          val argb = OrientedPictures.QUADRANTS[quadrant]
          val expected = Triple((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)
          val read = frame.average(fx, fy)
          withClue("tag ${orientation.exif} at ($fx, $fy) read $read, expected $expected") {
            (distance(read, expected) <= COLOR_TOLERANCE).shouldBeTrue()
          }
        }
      }
    }

  @Test
  fun `a gif still shows its first frame`() =
    runTest(timeout = 5.seconds * 60) {
      val size = AnimatedPictures.CANVAS
      val gif =
        AnimatedGifs.bytes(
          size,
          listOf(
            Op(0, 0, AnimatedPictures.Tiles.solid(size.width, size.height, FIRST)),
            Op(0, 0, AnimatedPictures.Tiles.solid(size.width, size.height, SECOND)),
          ),
          loops = 0,
        )
      val output = TestScratch.directory + "filmstrip-apple-still-gif.mp4"
      val composition = compositionOf { image(ImageSource.ofBytes(gif), LENGTH) }
      val statuses =
        withContext(Dispatchers.Default) { filmstrip.export(composition, SPEC, MediaSink.ofPath(output)).toList() }
      statuses.last().shouldBeInstanceOf<ExportStatus.Success>()
      val read = frameOf(output, LENGTH / 2).average(0.5f, 0.5f)
      NSFileManager.defaultManager.removeItemAtPath(output, error = null)

      assertClose(read, Triple((FIRST shr 16) and 0xFF, (FIRST shr 8) and 0xFF, FIRST and 0xFF), "the first frame")
    }

  private companion object {
    val FIRST = 0xFFE02020.toInt()
    val SECOND = 0xFF20C020.toInt()
    val LENGTH = 500.milliseconds
    val SPEC = ExportSpec(heightPx = 128)
    const val NEAR = 0.25f
    const val FAR = 0.75f
  }
}
