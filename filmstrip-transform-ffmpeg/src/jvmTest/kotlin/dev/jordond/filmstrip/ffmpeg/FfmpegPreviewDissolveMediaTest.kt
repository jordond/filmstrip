package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.internal.preview.FfmpegPreviewStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.support.flatClip
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegPreviewDissolveMediaTest : FfmpegPreviewCase() {
  private val spec = ExportSpec().withFrameRate(RATE)

  private data class Rgb(
    val red: Int,
    val green: Int,
    val blue: Int,
  )

  private class SlotFrame(
    val bytes: ByteArray,
    val centre: Rgb,
    val size: Size,
  )

  private fun clipOf(
    color: ArgbColor,
    length: Duration = 1.seconds,
  ): MediaSource = MediaSource.ofPath(flatClip(color, length, CLIP_SIZE, RATE_VALUE).absolutePath)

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
      SlotFrame(bytes, centreOf(bytes, stream.size), stream.size)
    } finally {
      stream.close()
    }
  }

  private fun centreOf(
    bytes: ByteArray,
    size: Size,
  ): Rgb {
    val at = (size.height / 2 * size.width + size.width / 2) * CHANNELS
    return Rgb(
      bytes[at].toInt() and BYTE_MASK,
      bytes[at + 1].toInt() and BYTE_MASK,
      bytes[at + 2].toInt() and BYTE_MASK,
    )
  }

  private suspend fun rgbAt(
    composition: Composition,
    slot: Long,
  ): Rgb = slotFrame(composition, slot, seeked = true).centre

  private fun mixed(
    from: Rgb,
    to: Rgb,
    progress: Double,
  ): Rgb =
    Rgb(
      dissolvedCode(from.red, to.red, progress),
      dissolvedCode(from.green, to.green, progress),
      dissolvedCode(from.blue, to.blue, progress),
    )

  private fun assertNear(
    read: Rgb,
    expected: Rgb,
    what: String,
  ) {
    withClue("$what read $read against $expected") {
      listOf(read.red - expected.red, read.green - expected.green, read.blue - expected.blue).forEach {
        (abs(it) <= READ_TOLERANCE).shouldBeTrue()
      }
    }
  }

  private fun assertSeparated(
    from: Rgb,
    to: Rgb,
  ) {
    withClue("a wrong weight of a tenth must miss by more than twice the read tolerance: $from against $to") {
      listOf(from.red - to.red, from.green - to.green, from.blue - to.blue).forEach {
        (abs(it) * WEIGHT_STEP).roundToInt() shouldBeGreaterThan 2 * READ_TOLERANCE
      }
    }
  }

  private suspend fun assertSlot(
    composition: Composition,
    slot: Long,
    expected: Rgb,
  ) {
    val seeked = slotFrame(composition, slot, seeked = true)
    val forward = slotFrame(composition, slot, seeked = false)
    val written = filterFrames.exportedFrame(composition, slot.toInt(), spec)
    assertNear(forward.centre, centreOf(written, forward.size), "forward slot $slot against the export")
    assertNear(forward.centre, expected, "forward slot $slot against the shared mix")
    assertNear(seeked.centre, centreOf(written, seeked.size), "slot $slot against the export")
    assertNear(seeked.centre, expected, "slot $slot against the shared mix")
    withClue("the seek to slot $slot read a different frame than reading forward did") {
      seeked.bytes.contentEquals(forward.bytes).shouldBeTrue()
    }
  }

  private suspend fun assertMixAcross(
    composition: Composition,
    window: ResolvedTransition,
    outgoing: Rgb,
    incoming: Rgb,
  ) {
    assertSeparated(outgoing, incoming)
    val first = window.slots.first
    val last = window.slots.last
    val count = last - first + 1
    assertSlot(composition, first - 2, outgoing)
    listOf(first + count / 4, first + count / 2, first + 3 * count / 4).forEach { slot ->
      val share = transitionProgressAt(slot, window.slots, window.easing)
      assertSlot(composition, slot, mixed(outgoing, incoming, share))
    }
    assertSlot(composition, last + 2, incoming)
  }

  private suspend fun clipsOf(composition: Composition): List<ResolvedClip> =
    engine
      .resolve(composition, spec)
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition.tracks
      .first()
      .clips

  private fun windowsOf(clips: List<ResolvedClip>): List<ResolvedTransition> =
    clips.mapNotNull { clip ->
      clip.transitionIn?.takeIf { it.partner is TransitionPartner.Clip && !it.slots.isEmpty() }
    }

  @Test
  fun `a seek into a dissolve reads the mix the export gives that slot and sits pure either side`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val composition =
        compositionOf {
          clip(first)
          clip(second) { transitionIn(TransitionKind.Dissolve, WINDOW) }
        }
      val window = windowsOf(clipsOf(composition)).single()

      val outgoing = rgbAt(compositionOf { clip(first) }, 5)
      val incoming = rgbAt(compositionOf { clip(second) }, 5)
      assertMixAcross(composition, window, outgoing, incoming)
    }

  @Test
  fun `a seek into the tail of a last clip dissolved into reads the mix toward its colour`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val composition =
        compositionOf {
          clip(first)
          clip(second) {
            transitionIn(TransitionKind.Dissolve, WINDOW)
            transitionOut(TransitionKind.FadeThrough(TAIL_COLOUR), WINDOW * 2)
          }
        }
      val closing = clipsOf(composition).last().transitionOut.shouldNotBeNull()

      val clip = rgbAt(compositionOf { clip(second) }, 5)
      val colour = rgbAt(composition, closing.slots.last)
      assertSeparated(clip, colour)
      assertSlot(composition, closing.slots.first - 2, clip)
      val count = closing.slots.last - closing.slots.first + 1
      listOf(closing.slots.first + count / 4, closing.slots.first + count / 2, closing.slots.first + 3 * count / 4)
        .forEach { slot ->
          val share = transitionProgressAt(slot, closing.slots, closing.easing)
          assertSlot(composition, slot, mixed(clip, colour, share))
        }
    }

  @Test
  fun `a seek into a dissolve on a later pass of a looping primary reads the export's mix`() =
    runTest(timeout = TIMEOUT) {
      val first = clipOf(RED)
      val second = clipOf(CYAN)
      val bed = File.createTempFile("filmstrip-bed", ".wav").also { it.deleteOnExit() }
      val sine = "sine=d=${LOOP_RUN.toDouble(DurationUnit.SECONDS)}"
      ProcessBuilder(hostFfmpeg, "-y", "-v", "error", "-f", "lavfi", "-i", sine, bed.path).start().waitFor() shouldBe 0
      val composition =
        Composition(
          listOf(
            Track(
              listOf(Clip(first), Clip(second, transitionIn = Transition(TransitionKind.Dissolve, WINDOW))),
              looping = true,
            ),
            Track(listOf(Clip(MediaSource.ofPath(bed.path))), content = TrackContent.Audio),
          ),
        )
      val windows = windowsOf(clipsOf(composition))
      (windows.size >= 2).shouldBeTrue()

      val outgoing = rgbAt(compositionOf { clip(first) }, 5)
      val incoming = rgbAt(compositionOf { clip(second) }, 5)
      assertMixAcross(composition, windows.last(), outgoing, incoming)
    }

  private companion object {
    const val RATE_VALUE = 25
    val RATE = FrameRate.of(RATE_VALUE)
    val CLIP_SIZE = Size(320, 192)
    val WINDOW = 400.milliseconds
    val LOOP_RUN = 3.seconds
    const val READ_TOLERANCE = 4
    const val WEIGHT_STEP = 0.1
    const val BYTE_MASK = 0xFF
    val RED = ArgbColor(0xFFE02020.toInt())
    val CYAN = ArgbColor(0xFF20E0E0.toInt())
    val TAIL_COLOUR = ArgbColor(0xFFFF0000.toInt())
  }
}
