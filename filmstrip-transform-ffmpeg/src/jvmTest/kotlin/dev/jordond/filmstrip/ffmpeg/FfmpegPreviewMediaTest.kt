package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.diagnostics.DiagnosticEvent
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.OverlayFrame
import dev.jordond.filmstrip.effects.overlay.OverlayOffset
import dev.jordond.filmstrip.effects.overlay.animatedBy
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.lowering.writtenPixelFormat
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.BAR_FILL
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_COLOR
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.PROBE_SIDE
import dev.jordond.filmstrip.ffmpeg.support.assertNear
import dev.jordond.filmstrip.ffmpeg.support.channelsOf
import dev.jordond.filmstrip.ffmpeg.support.containedRect
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegPreviewMediaTest : FfmpegPreviewCase() {
  @Test
  fun `the preview and the export run the same filter graph`() =
    runTest(timeout = TIMEOUT) {
      val composition = graded()
      val output = File.createTempFile("filmstrip-preview-parity", ".mp4").also { it.delete() }

      val verdict = engine.plan(composition, ExportSpec())
      val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
      val finished = engine.export(plan, MediaSink.ofPath(output.absolutePath)).toList().last()
      if (finished is ExportStatus.Failure) fail("the export refused the fixture: ${finished.error.message}")

      val opened = engine.openPreview(composition, ExportSpec()).shouldBeInstanceOf<PreviewStreamResult.Opened>()
      opened.stream.close()
      output.delete()

      val written = writtenPixelFormat(null)
      graphOf(DiagnosticEvent.PREVIEW) shouldBe
        "${graphOf(DiagnosticEvent.INVOCATION)};[vout]format=pix_fmts=$written[vshown]"
    }

  @Test
  fun `a trimmed copy pumps only the slots the export writes`() =
    runTest(timeout = TIMEOUT) {
      listOf(ROUNDS_DOWN_TRIM, ROUNDS_UP_TRIM).forEach { end ->
        val edit = copied(end)
        val resolved = resolved(edit)
        val rate = resolved.output.frameRate
        resolved.path shouldBe ExportPath.Copy

        listOf(Duration.ZERO, OFF_GRID_POSITION).forEach { at ->
          val stream = open(edit, at)
          var delivered = 0L
          try {
            while (stream.next() != null) delivered++
          } finally {
            stream.close()
          }
          delivered shouldBe resolved.videoSlots - outputSlotOf(at, rate)
        }
      }
    }

  @Test
  fun `a clip overlay pushed off a letterboxed clip is cut at the clip's edge`() =
    runTest(timeout = TIMEOUT) {
      val tracks = resolved(letterboxed()).tracks
      val clip = tracks.first().clips.first()
      val source =
        clip.info.video
          .shouldNotBeNull()
          .displaySize
      val image = ImageSource.ofBytes(OVERLAY_SQUARE)
      val placed = ImageOverlay(image, Corner.TopStart, scale = CLIP_OVERLAY_SCALE).placedOn(source, OVERLAY_SIZE)
      val unmoved = placed.rectOn(source)
      val push = OverlayFrame(offset = OverlayOffset(-(unmoved.left + unmoved.width / 2), 0f))
      val pushed =
        ImageOverlay(image, Corner.TopStart, scale = CLIP_OVERLAY_SCALE, animation = OverlayAnimation { push })
      val rect = placed.animatedBy(push).rectOn(source)
      withClue("the overlay at $rect does not straddle the clip's edge") {
        (rect.left < 0f && rect.right > 0f).shouldBeTrue()
      }

      val (size, bare) = sizedFrame(letterboxed(), PROBE_POSITION)
      val (markedSize, marked) = sizedFrame(letterboxed(pushed), PROBE_POSITION)
      markedSize shouldBe size
      val picture = containedRect(source, size)
      val middle = rect.top + rect.height / 2

      assertNear(
        marked.readAt(size, picture, rect.right / 2, middle),
        channelsOf(OVERLAY_COLOR),
        "the overlay's half on the clip",
      )
      assertNear(
        marked.readAt(size, picture, rect.left / 2, middle),
        channelsOf(BAR_FILL.argb),
        "the bar beside the clip",
      )
      listOf(
        (rect.right + 1f) / 2 to middle,
        rect.right / 2 to (rect.bottom + 1f) / 2,
      ).forEach { (x, y) ->
        assertNear(
          marked.readAt(size, picture, x, y),
          bare.readAt(size, picture, x, y),
          "the clip at $x, $y",
        )
      }
    }

  @Test
  fun `a frame is the composition's own frame, tightly packed`() =
    runTest(timeout = TIMEOUT) {
      val stream = open(graded(), Duration.ZERO)
      try {
        stream.size shouldBe FIXTURE_FRAME
        stream.next().shouldNotBeNull().size shouldBe FIXTURE_FRAME.width * FIXTURE_FRAME.height * CHANNELS
      } finally {
        stream.close()
      }
    }

  @Test
  fun `a composition of two clips opens at the playhead`() =
    runTest(timeout = TIMEOUT) {
      val stream = open(twoClips(), PROBE_POSITION)
      try {
        stream.startPosition shouldBe PROBE_POSITION
      } finally {
        stream.close()
      }
    }

  @Test
  fun `a track that starts after a gap opens at the head`() =
    runTest(timeout = TIMEOUT) {
      val delayed = twoClips().let { it.withTracks(it.tracks.map { track -> track.withStart(GAP) }) }
      val stream = open(delayed, GAP + PROBE_POSITION)
      try {
        stream.startPosition shouldBe Duration.ZERO
      } finally {
        stream.close()
      }
    }

  @Test
  fun `a preview run to the end of the composition ends rather than hanging`() =
    runTest(timeout = TIMEOUT) {
      val stream = open(graded(), FIXTURE_LENGTH - FIXTURE_FRAME_STEP * TAIL_FRAMES)
      try {
        var frames = 0
        while (stream.next() != null) frames++
        frames shouldBe TAIL_FRAMES
      } finally {
        stream.close()
      }
    }

  @Test
  fun `closing a stream leaves no process behind`() =
    runTest(timeout = TIMEOUT) {
      val stream = open(graded(), Duration.ZERO)
      val pid = withClue("the pump reported no process id") { stream.processId.shouldNotBeNull() }
      withClue("the pump delivered no frame") { stream.next().shouldNotBeNull() }

      stream.close()

      val handle = ProcessHandle.of(pid)
      (handle.isPresent && handle.get().isAlive) shouldBe false
    }

  private fun copied(end: Duration): Composition {
    withClue("the fixture ${landscape.absolutePath} was not downloaded") { landscape.isFile.shouldBeTrue() }
    return Composition(
      tracks =
        listOf(
          Track(listOf(Clip(MediaSource.ofPath(landscape.absolutePath), TimeRange.of(Duration.ZERO, end)))),
        ),
    )
  }

  private fun twoClips(): Composition {
    withClue("the fixtures were not downloaded") { (landscape.isFile && portrait.isFile).shouldBeTrue() }
    return Composition(
      tracks =
        listOf(
          Track(
            listOf(
              Clip(MediaSource.ofPath(landscape.absolutePath), TimeRange.of(Duration.ZERO, 1.seconds)),
              Clip(MediaSource.ofPath(portrait.absolutePath), TimeRange.of(Duration.ZERO, 1.seconds)),
            ),
          ),
        ),
      effects = listOf(Brightness(BRIGHTNESS)),
    )
  }

  private suspend fun sizedFrame(
    composition: Composition,
    at: Duration,
  ): Pair<Size, ByteArray> {
    val stream = open(composition, at)
    return try {
      stream.size to withClue("the pump delivered no frame at $at") { stream.next().shouldNotBeNull() }
    } finally {
      stream.close()
    }
  }

  private fun letterboxed(clipOverlay: ImageOverlay? = null): Composition {
    withClue("the fixture ${portrait.absolutePath} was not downloaded") { portrait.isFile.shouldBeTrue() }
    return compositionOf {
      clip(MediaSource.ofPath(portrait.absolutePath)) {
        clipOverlay?.let { mark -> effects { add(mark) } }
      }
      effects { crop(AspectRatio.Landscape, fit = Fit.Contain) }
      fill(Fill.Solid(BAR_FILL))
    }
  }

  private fun ByteArray.readAt(
    size: Size,
    picture: NormalizedRect,
    x: Float,
    y: Float,
  ): Triple<Int, Int, Int> {
    val centreX = ((picture.left + x * picture.width) * size.width).toInt()
    val centreY = ((picture.top + y * picture.height) * size.height).toInt()
    val sums = IntArray(RGB)
    for (row in centreY - PROBE_SIDE / 2 until centreY + PROBE_SIDE / 2) {
      for (column in centreX - PROBE_SIDE / 2 until centreX + PROBE_SIDE / 2) {
        val at = (row * size.width + column) * CHANNELS
        repeat(RGB) { channel -> sums[channel] += this[at + channel].toInt() and 0xFF }
      }
    }
    val count = PROBE_SIDE * PROBE_SIDE
    return Triple(sums[0] / count, sums[1] / count, sums[2] / count)
  }

  private fun graphOf(name: String): String {
    val command =
      synchronized(commands) { commands.lastOrNull { it.name == name } }
        ?: fail("no $name command was reported")
    return command.detail
      .getValue(DiagnosticEvent.Detail.COMMAND)
      .substringAfter("-filter_complex ")
      .substringBefore(" -map ")
  }

  private companion object {
    val GAP = 500.milliseconds
    val ROUNDS_DOWN_TRIM = 1_010.milliseconds
    val ROUNDS_UP_TRIM = 1_020.milliseconds

    const val CLIP_OVERLAY_SCALE = 0.4f

    const val RGB = 3
  }
}
