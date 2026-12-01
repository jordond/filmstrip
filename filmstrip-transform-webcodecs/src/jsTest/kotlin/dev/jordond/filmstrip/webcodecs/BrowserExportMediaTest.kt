package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.color.Contrast
import dev.jordond.filmstrip.effects.geometry.CropRect
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.toSourceOrNull
import dev.jordond.filmstrip.webcodecs.internal.render.BrowserCompositor
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

/**
 * The whole published pipeline in a real browser: clips are synthesised, planned and exported
 * through the public facade, then decoded back through a reader that never saw the encoder.
 *
 * The assertions look at where a pixel landed, not only at how many there were. A frame counter
 * cannot tell an upside-down export from an upright one.
 */
class BrowserExportMediaTest : BrowserExportCase() {
  @Test
  fun exportKeepsTheSourceUpright() =
    runTest {
      val bytes =
        makeClip { _, y ->
          if (y < HALF) Rgb.Red else Rgb.Blue
        }
      val success = exportOf(compositionOf(MediaSource.Bytes(bytes)), MediaSink.Uri(""))

      val frame =
        withClue("the export decoded no frames") {
          decodeFrames(outputOf(success)).firstOrNull().shouldNotBeNull()
        }
      val top = frame.at(x = 0.5, y = 0.25)
      val bottom = frame.at(x = 0.5, y = 0.75)
      withClue("the top of the frame was $top, and the source's top was red") { top.isNear(Rgb.Red) shouldBe true }
      withClue("the bottom of the frame was $bottom, and the source's bottom was blue") {
        bottom.isNear(Rgb.Blue) shouldBe true
      }
    }

  @Test
  fun cropKeepsTheRequestedRegionTheRightWayUp() =
    runTest {
      // The built-in resolver builds a crop matrix as `offsetV = 1 - rect.bottom`, which is only the
      // right region once the upload is flipped. Retaining filmstrip's top half has to come out as
      // the source's top half, and nothing but it.
      val bytes = makeClip { _, y -> if (y < HALF) Rgb.Red else Rgb.Blue }
      val composition =
        Composition(
          tracks =
            listOf(
              Track(
                listOf(
                  Clip(MediaSource.Bytes(bytes), effects = listOf(CropRect(NormalizedRect(0f, 0f, 1f, 0.5f)))),
                ),
              ),
            ),
          audio = AudioSpec.Remove,
        )
      val success = exportOf(composition, MediaSink.Uri(""))

      val frame = decodeFrames(outputOf(success)).firstOrNull().shouldNotBeNull()
      for (y in listOf(0.15, 0.5, 0.85)) {
        for (x in listOf(0.1, 0.5, 0.9)) {
          val color = frame.at(x, y)
          withClue("the crop kept $color at ($x, $y), and the source's top half was red") {
            color.isNear(Rgb.Red) shouldBe true
          }
        }
      }
    }

  // Halving reads as half the signal, not as a lifted black: an additive brightness of the same
  // size would land this grey near white instead.
  @Test
  fun brightnessScalesEveryChannel() =
    runTest {
      val bytes = makeClip(color = Rgb.Grey)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.Bytes(bytes), effects = listOf(Brightness(HALF_BRIGHTNESS)))))),
          audio = AudioSpec.Remove,
        )
      val success = exportOf(composition, MediaSink.Uri(""))

      val frame = decodeFrames(outputOf(success)).firstOrNull().shouldNotBeNull()
      val dimmed = frame.at(x = 0.5, y = 0.5)
      val expected = Rgb(Rgb.Grey.red / 2, Rgb.Grey.green / 2, Rgb.Grey.blue / 2)
      withClue("a half-brightness clip encoded as $dimmed, and half of ${Rgb.Grey} is $expected") {
        dimmed.isNear(expected) shouldBe true
      }
    }

  // The other color effects lower through the same uniform, so one that pivots rather than scales
  // proves the whole matrix reached the shader and not only its diagonal.
  @Test
  fun contrastStretchesAboutMidGrey() =
    runTest {
      val contrast = Contrast(STRETCHED_CONTRAST)
      val bytes = makeClip(color = PIVOT_SPREAD)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.Bytes(bytes), effects = listOf(contrast))))),
          audio = AudioSpec.Remove,
        )
      val success = exportOf(composition, MediaSink.Uri(""))

      val frame = decodeFrames(outputOf(success)).firstOrNull().shouldNotBeNull()
      val stretched = frame.at(x = 0.5, y = 0.5)
      val expected = PIVOT_SPREAD.graded(contrast)
      withClue("a contrast of $STRETCHED_CONTRAST encoded $PIVOT_SPREAD as $stretched, and the matrix says $expected") {
        stretched.isNear(expected) shouldBe true
      }
    }

  @Test
  fun aUriSinkHandsBackABlobUrl() =
    runTest {
      val success = exportOf(compositionOf(MediaSource.Bytes(makeClip())), MediaSink.Uri(""))

      val output = success.output.shouldBeInstanceOf<MediaOutput.ObjectUrl>()
      withClue("a Uri sink handed back ${output.url}") { output.url.startsWith("blob:") shouldBe true }
      withClue("the blob url decoded nothing") {
        decodeFrames(output.toSourceOrNull().shouldNotBeNull()).isNotEmpty() shouldBe true
      }
    }

  @Test
  fun aTemporarySinkResolvesToAName() =
    runTest {
      val success = exportOf(compositionOf(MediaSource.Bytes(makeClip())), MediaSink.Temporary)

      val output = success.output.shouldBeInstanceOf<MediaOutput.Download>()
      withClue("a Temporary sink resolved to ${output.fileName}") { output.fileName.endsWith(".mp4") shouldBe true }
      recordedDownloads().last() shouldBe output.fileName
    }

  @Test
  fun aPathWhoseDirectoryIsMissingStillDownloads() =
    runTest {
      val sink = MediaSink.Path("/filmstrip-absent/nested/out.mp4")

      val success = exportOf(compositionOf(MediaSource.Bytes(makeClip())), sink)

      success.output shouldBe MediaOutput.Download("out.mp4")
      recordedDownloads().last() shouldBe "out.mp4"
    }

  @Test
  fun compositorsAreHandedBack() {
    // A browser keeps around sixteen live WebGL contexts, but headless Chrome evicts the oldest
    // rather than refusing the next, so what this holds is only that the release path runs cleanly
    // however many exports a page makes.
    repeat(CONTEXT_CHURN) { BrowserCompositor.create(64, 64, Fill.Black).release() }
  }

  @Test
  fun cancellingStopsBeforeSuccess() =
    runTest {
      val filmstrip = webCodecsFilmstrip()
      val plan = planOf(filmstrip, compositionOf(MediaSource.Bytes(makeClip(frames = 60))))

      val statuses =
        filmstrip
          .export(plan, MediaSink.Uri(""))
          .takeWhile { it !is ExportStatus.Progress }
          .toList()

      withClue("a cancelled export still finished: ${statuses.map { it::class.simpleName }}") {
        statuses.none { it is ExportStatus.Success } shouldBe true
      }
    }
}
