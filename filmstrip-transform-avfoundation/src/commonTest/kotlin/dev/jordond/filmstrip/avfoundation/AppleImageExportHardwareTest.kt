package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleImageExportHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `holds an image-only composition for the length it declares`() =
    runTest(timeout = TIMEOUT) {
      val output = temporaryPath("image-only")
      val success = exported(composition(photoClip(PHOTO)), ExportSpec(), output)

      success.info.duration shouldBeCloseTo PHOTO
      success.info.video.shouldNotBeNull()
      success.info.video?.displaySize shouldBe PHOTO_SIZE

      remove(output)
    }

  @Test
  fun `draws the photo over the whole frame of an image-only composition`() =
    runTest(timeout = TIMEOUT) {
      val output = temporaryPath("image-only-pixels")
      exported(composition(photoClip(PHOTO)), ExportSpec(), output)

      val frame = frameOf(output, PHOTO * MIDDLE)
      assertClose(frame.average(0.5f, 0.5f), PHOTO_COLOR, "the photo's centre")
      assertClose(frame.average(0.1f, 0.1f), PHOTO_COLOR, "the photo's top left")
      assertClose(frame.average(0.9f, 0.9f), PHOTO_COLOR, "the photo's bottom right")

      remove(output)
    }

  @Test
  fun `keeps a photo's time when it is last in the sequence`() =
    runTest(timeout = TIMEOUT) {
      val clip = fixture("apple_export_a.mp4")
      val output = temporaryPath("image-last")

      val success = exported(composition(videoClip(clip), photoClip(PHOTO)), ExportSpec(), output)

      success.info.duration shouldBeCloseTo CLIP + PHOTO
      assertClose(
        frameOf(output, CLIP + PHOTO * MIDDLE).average(0.5f, 0.5f),
        PHOTO_COLOR,
        "the photo at the end of the timeline",
      )

      remove(output)
    }

  @Test
  fun `puts the photo in the middle of its own span between two clips`() =
    runTest(timeout = TIMEOUT) {
      val first = fixture("apple_export_a.mp4")
      val second = fixture("apple_export_b.mp4")
      val output = temporaryPath("video-photo-video")

      val edit = composition(videoClip(first), photoClip(PHOTO), videoClip(second))
      val success = exported(edit, ExportSpec(), output)

      success.info.duration shouldBeCloseTo CLIP + PHOTO + CLIP
      assertClose(frameOf(output, CLIP + EDGE).average(0.5f, 0.5f), PHOTO_COLOR, "the photo's opening")
      assertClose(frameOf(output, CLIP + PHOTO * MIDDLE).average(0.5f, 0.5f), PHOTO_COLOR, "the photo's middle")
      assertClose(frameOf(output, CLIP + PHOTO - EDGE).average(0.5f, 0.5f), PHOTO_COLOR, "the photo's close")

      assertNotPhoto(frameOf(output, CLIP / 2).average(0.5f, 0.5f), "the clip before the photo")
      assertNotPhoto(frameOf(output, CLIP + PHOTO + CLIP / 2).average(0.5f, 0.5f), "the clip after the photo")

      remove(output)
    }

  @Test
  fun `exports a still handed over as bytes`() =
    runTest(timeout = TIMEOUT) {
      val bytes = readBytes(photoFile())

      val output = temporaryPath("image-bytes")
      val clip = MediaSource.Image(ImageSource.ofBytes(bytes), PHOTO)
      val success = exported(composition(clip), ExportSpec(), output)

      success.info.duration shouldBeCloseTo PHOTO
      assertClose(frameOf(output, PHOTO * MIDDLE).average(0.5f, 0.5f), PHOTO_COLOR, "the photo from bytes")

      remove(output)
    }

  @Test
  fun `holds a trimmed still for the length the trim kept`() =
    runTest(timeout = TIMEOUT) {
      val output = temporaryPath("image-trimmed")
      val edit =
        compositionOf {
          image(ImageSource.ofPath(photoFile()), 4.seconds) { trim(1.seconds, 3.seconds) }
        }

      val success = exported(edit, ExportSpec(), output)

      success.info.duration shouldBeCloseTo 2.seconds
      assertClose(frameOf(output, 1.seconds).average(0.5f, 0.5f), PHOTO_COLOR, "the trimmed photo")

      remove(output)
    }

  @Test
  fun `holds a still whose length is not a whole number of cuts`() =
    runTest(timeout = TIMEOUT) {
      val output = temporaryPath("image-part-cut")

      val success = exported(composition(photoClip(RAGGED_PHOTO)), ExportSpec(), output)

      success.info.duration shouldBeCloseTo RAGGED_PHOTO
      assertClose(
        frameOf(output, RAGGED_PHOTO - EDGE).average(0.5f, 0.5f),
        PHOTO_COLOR,
        "the end of the part cut",
      )

      remove(output)
    }

  @Test
  fun `never copies a composition carrying a still`() =
    runTest(timeout = TIMEOUT) {
      val clip = fixture("apple_export_a.mp4")

      val alone = plan(compositionOf { clip(MediaSource.ofPath(clip)) })
      alone.path shouldBe ExportPath.Copy

      plan(composition(videoClip(clip), photoClip(PHOTO))).path shouldBe ExportPath.Transcode
    }

  private suspend fun plan(
    composition: Composition,
    spec: ExportSpec = ExportSpec(),
  ) = when (val verdict = withContext(Dispatchers.Default) { filmstrip.plan(composition, spec) }) {
    is Verdict.Capable -> verdict.plan
    is Verdict.Degraded -> verdict.plan
    is Verdict.Incapable -> error(verdict.reasons.joinToString { it.message })
  }

  private suspend fun exported(
    composition: Composition,
    spec: ExportSpec,
    output: String,
  ): ExportStatus.Success =
    withContext(Dispatchers.Default) {
      plan(composition, spec)

      val statuses = filmstrip.export(composition, spec, MediaSink.ofPath(output)).toList()
      when (val finished = statuses.last()) {
        is ExportStatus.Failure -> error(finished.error.message)
        else -> finished.shouldBeInstanceOf<ExportStatus.Success>()
      }
    }

  private fun composition(vararg sources: MediaSource): Composition =
    compositionOf {
      sources.forEach { source ->
        when (source) {
          is MediaSource.Image -> image(source.image, source.duration)
          else -> clip(source) { trim(Duration.ZERO, CLIP) }
        }
      }
    }

  private fun videoClip(path: String): MediaSource = MediaSource.ofPath(path)

  private fun photoClip(duration: Duration): MediaSource = MediaSource.Image(ImageSource.ofPath(photoFile()), duration)

  private fun photoFile(): String = photoFixture("filmstrip-apple-photo", PHOTO_SIZE, PHOTO_COLOR)

  private fun temporaryPath(name: String): String = TestScratch.directory + "filmstrip-apple-$name.mp4"

  private fun remove(path: String) {
    NSFileManager.defaultManager.removeItemAtPath(path, error = null)
  }

  private fun assertNotPhoto(
    actual: Triple<Int, Int, Int>,
    label: String,
  ) {
    withClue("expected $label to be a video frame, but it read as the photo at $actual") {
      (distance(actual, PHOTO_COLOR) > COLOR_TOLERANCE).shouldBeTrue()
    }
  }

  private infix fun Duration.shouldBeCloseTo(expected: Duration) =
    withClue("expected about $expected, got $this") {
      ((this - expected).absoluteValue <= DURATION_TOLERANCE).shouldBeTrue()
    }

  private companion object {
    val TIMEOUT = 2.seconds * 60

    val CLIP = 1.seconds
    val PHOTO = 2.seconds

    val RAGGED_PHOTO = 1_733.milliseconds

    val EDGE = 200.milliseconds

    const val MIDDLE = 0.4

    val PHOTO_SIZE = Size(640, 360)

    val PHOTO_COLOR = Triple(0x11, 0xC2, 0xAA)

    val DURATION_TOLERANCE = 150.milliseconds
  }
}
