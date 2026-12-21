package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.internal.preview.FfmpegPreviewStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.support.edgeAt
import dev.jordond.filmstrip.ffmpeg.support.extentIn
import dev.jordond.filmstrip.ffmpeg.support.flatClip
import dev.jordond.filmstrip.ffmpeg.support.revealsAt
import dev.jordond.filmstrip.ffmpeg.support.wipeSlotsOf
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegPreviewWipeMediaTest : FfmpegPreviewCase() {
  private val spec = ExportSpec().withFrameRate(RATE)

  private data class Rgb(
    val red: Int,
    val green: Int,
    val blue: Int,
  )

  private class SlotFrame(
    val bytes: ByteArray,
    val size: Size,
  ) {
    fun at(
      x: Int,
      y: Int,
    ): Rgb {
      val offset = (y * size.width + x) * CHANNELS
      return Rgb(
        bytes[offset].toInt() and BYTE_MASK,
        bytes[offset + 1].toInt() and BYTE_MASK,
        bytes[offset + 2].toInt() and BYTE_MASK,
      )
    }
  }

  private fun clipOf(color: ArgbColor): MediaSource =
    MediaSource.ofPath(flatClip(color, 1.seconds, CLIP_SIZE, RATE_VALUE).absolutePath)

  private suspend fun slotFrame(
    composition: Composition,
    slot: Long,
    seeked: Boolean,
  ): SlotFrame {
    val result = engine.openPreview(composition, spec, at = outputSlotTime(if (seeked) slot else 0, RATE))
    val opened =
      result as? PreviewStreamResult.Opened
        ?: fail("the preview was refused: ${(result as PreviewStreamResult.Refused).error}")
    val stream = opened.stream.shouldBeInstanceOf<FfmpegPreviewStream>()
    return try {
      val landed = outputSlotOf(stream.startPosition, RATE)
      val frames = (slot - landed).toInt() + 1
      val bytes = withClue("the pump ran out") { List(frames) { stream.next().shouldNotBeNull() }.last() }
      SlotFrame(bytes, stream.size)
    } finally {
      stream.close()
    }
  }

  private suspend fun windowOf(
    composition: Composition,
    last: Boolean,
  ): ResolvedTransition {
    val clips =
      engine
        .resolve(composition, spec)
        .shouldBeInstanceOf<ResolveResult.Resolved>()
        .composition.tracks
        .first()
        .clips
    return (if (last) clips.last().transitionOut else clips[1].transitionIn).shouldNotBeNull()
  }

  private fun assertLine(
    frame: SlotFrame,
    from: TransitionEdge,
    edge: Int,
    earlier: Rgb,
    later: Rgb,
    what: String,
  ) {
    val horizontal = from == TransitionEdge.Start || from == TransitionEdge.End
    val threshold =
      when (from) {
        TransitionEdge.Start, TransitionEdge.Top -> edge
        TransitionEdge.End -> frame.size.width - edge
        TransitionEdge.Bottom -> frame.size.height - edge
      }
    val length = if (horizontal) frame.size.width else frame.size.height
    for (along in 0 until length) {
      if (abs(along - threshold) <= EDGE_BAND) continue
      val x = if (horizontal) along else frame.size.width / 2
      val y = if (horizontal) frame.size.height / 2 else along
      val expected = if (from.revealsAt(x, y, edge, frame.size)) later else earlier
      val read = frame.at(x, y)
      withClue("$what at ($x,$y) read $read against $expected") {
        listOf(read.red - expected.red, read.green - expected.green, read.blue - expected.blue).forEach {
          (abs(it) <= READ_TOLERANCE).shouldBeTrue()
        }
      }
    }
  }

  private suspend fun assertSlot(
    composition: Composition,
    window: ResolvedTransition,
    from: TransitionEdge,
    slot: Long,
    earlier: Rgb,
    later: Rgb,
  ) {
    val edge = edgeAt(window, slot, from.extentIn(CLIP_SIZE))
    val seeked = slotFrame(composition, slot, seeked = true)
    val forward = slotFrame(composition, slot, seeked = false)
    val written = filterFrames.exportedFrame(composition, slot.toInt(), spec)
    assertLine(seeked, from, edge, earlier, later, "seek to slot $slot")
    assertLine(forward, from, edge, earlier, later, "forward slot $slot")
    assertLine(SlotFrame(written, seeked.size), from, edge, earlier, later, "export slot $slot")
    withClue("the seek to slot $slot read a different frame than reading forward did") {
      seeked.bytes.contentEquals(forward.bytes).shouldBeTrue()
    }
  }

  private suspend fun centre(
    composition: Composition,
    slot: Long,
  ): Rgb = slotFrame(composition, slot, seeked = true).let { it.at(it.size.width / 2, it.size.height / 2) }

  @Test
  fun `a seek into a clip wipe reads the shared edge the export gives that slot`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val from = TransitionEdge.Start
      val composition =
        compositionOf {
          clip(first)
          clip(second) { transitionIn(TransitionKind.Wipe(from), WINDOW) }
        }
      val window = windowOf(composition, last = false)

      val outgoing = centre(compositionOf { clip(first) }, PLAIN_SLOT)
      val incoming = centre(compositionOf { clip(second) }, PLAIN_SLOT)
      val slots = wipeSlotsOf(window, from.extentIn(CLIP_SIZE))
      listOf(
        slots.even,
        slots.odd,
        slots.third,
      ).forEach { assertSlot(composition, window, from, it, outgoing, incoming) }
    }

  @Test
  fun `a seek into the tail of a last clip wipes the fill in from the edge`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val from = TransitionEdge.Bottom
      val composition =
        compositionOf {
          clip(first)
          clip(second) { transitionOut(TransitionKind.Wipe(from), WINDOW) }
          fill(Fill.Solid(FILL))
        }
      val window = windowOf(composition, last = true)

      val clip = centre(compositionOf { clip(second) }, PLAIN_SLOT)
      val colour = centre(composition, window.slots.last)
      val slots = wipeSlotsOf(window, from.extentIn(CLIP_SIZE))
      listOf(slots.even, slots.odd, slots.third).forEach { assertSlot(composition, window, from, it, clip, colour) }
    }

  private companion object {
    const val RATE_VALUE = 25
    val RATE = FrameRate.of(RATE_VALUE)
    val CLIP_SIZE = Size(322, 194)
    val WINDOW = 480.milliseconds
    const val PLAIN_SLOT = 5L
    const val READ_TOLERANCE = 4
    const val EDGE_BAND = 3
    const val BYTE_MASK = 0xFF
    val RED = ArgbColor(0xFFE02020.toInt())
    val CYAN = ArgbColor(0xFF20E0E0.toInt())
    val FILL = ArgbColor(0xFFFF00FF.toInt())
  }
}
