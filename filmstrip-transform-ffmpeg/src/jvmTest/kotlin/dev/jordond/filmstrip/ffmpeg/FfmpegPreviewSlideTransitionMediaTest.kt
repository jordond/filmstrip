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
import dev.jordond.filmstrip.ffmpeg.support.Move
import dev.jordond.filmstrip.ffmpeg.support.extentIn
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.ffmpeg.support.moveSlotsOf
import dev.jordond.filmstrip.ffmpeg.support.offsetAt
import dev.jordond.filmstrip.ffmpeg.support.pickOf
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegPreviewSlideTransitionMediaTest : FfmpegPreviewCase() {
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

  private fun quarteredClip(colours: List<ArgbColor>): MediaSource {
    val (topLeft, topRight, bottomLeft, bottomRight) = colours.map { hex(it) }
    val target = File.createTempFile("filmstrip-quartered", ".mp4").also { it.deleteOnExit() }
    val width = CLIP_SIZE.width - SPLIT_X
    val height = CLIP_SIZE.height - SPLIT_Y
    val picture =
      "color=c=$topLeft:s=${CLIP_SIZE.width}x${CLIP_SIZE.height}:r=$RATE_VALUE:d=1," +
        "drawbox=x=$SPLIT_X:y=0:w=$width:h=$SPLIT_Y:color=$topRight:t=fill," +
        "drawbox=x=0:y=$SPLIT_Y:w=$SPLIT_X:h=$height:color=$bottomLeft:t=fill," +
        "drawbox=x=$SPLIT_X:y=$SPLIT_Y:w=$width:h=$height:color=$bottomRight:t=fill,format=yuv420p"
    val command =
      listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", picture) +
        listOf("-c:v", "libx264", "-pix_fmt", "yuv420p", target.absolutePath)
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    val log = process.inputStream.readAllBytes().decodeToString()
    withClue("ffmpeg could not write the quartered clip: $log") { process.waitFor() shouldBe 0 }
    return MediaSource.ofPath(target.absolutePath)
  }

  private fun hex(colour: ArgbColor): String = "0x" + (colour.argb and RGB_MASK).toString(HEX).padStart(HEX_DIGITS, '0')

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

  private suspend fun quartersOf(composition: Composition): List<Rgb> {
    val frame = slotFrame(composition, PLAIN_SLOT, seeked = true)
    return listOf(
      frame.at(SPLIT_X / 2, SPLIT_Y / 2),
      frame.at((SPLIT_X + CLIP_SIZE.width) / 2, SPLIT_Y / 2),
      frame.at(SPLIT_X / 2, (SPLIT_Y + CLIP_SIZE.height) / 2),
      frame.at((SPLIT_X + CLIP_SIZE.width) / 2, (SPLIT_Y + CLIP_SIZE.height) / 2),
    )
  }

  private class Region(
    val later: Boolean,
    val quarter: Int,
  )

  private fun regionAt(
    move: Move,
    from: TransitionEdge,
    x: Int,
    y: Int,
    offset: Int,
  ): Region {
    val pick = pickOf(move, from, x, y, offset, CLIP_SIZE)
    val quarter = (if (pick.x >= SPLIT_X) 1 else 0) + (if (pick.y >= SPLIT_Y) 2 else 0)
    return Region(pick.later, quarter)
  }

  private fun nearBoundary(
    move: Move,
    from: TransitionEdge,
    x: Int,
    y: Int,
    offset: Int,
  ): Boolean {
    val here = regionAt(move, from, x, y, offset)
    return (-EDGE_BAND..EDGE_BAND).any { d ->
      listOf(x + d to y, x to y + d).any { (nx, ny) ->
        nx in 0 until CLIP_SIZE.width && ny in 0 until CLIP_SIZE.height &&
          regionAt(move, from, nx, ny, offset).let { it.later != here.later || it.quarter != here.quarter }
      }
    }
  }

  private fun assertMoved(
    frame: SlotFrame,
    move: Move,
    from: TransitionEdge,
    offset: Int,
    earlier: List<Rgb>,
    later: List<Rgb>,
    what: String,
  ) {
    var checked = 0
    for (y in 0 until CLIP_SIZE.height step PROBE_STEP) {
      for (x in 0 until CLIP_SIZE.width step PROBE_STEP) {
        if (nearBoundary(move, from, x, y, offset)) continue
        val region = regionAt(move, from, x, y, offset)
        val expected = (if (region.later) later else earlier)[region.quarter]
        val read = frame.at(x, y)
        withClue("$what at ($x,$y) read $read against $expected") {
          listOf(read.red - expected.red, read.green - expected.green, read.blue - expected.blue).forEach {
            abs(it) shouldBeLessThanOrEqual READ_TOLERANCE
          }
        }
        checked++
      }
    }
    withClue("$what checked no pixel") { (checked > 0).shouldBeTrue() }
  }

  private suspend fun assertSlot(
    composition: Composition,
    window: ResolvedTransition,
    move: Move,
    from: TransitionEdge,
    slot: Long,
    earlier: List<Rgb>,
    later: List<Rgb>,
  ) {
    val offset = offsetAt(window, slot, from.extentIn(CLIP_SIZE))
    val seeked = slotFrame(composition, slot, seeked = true)
    val forward = slotFrame(composition, slot, seeked = false)
    val written = filterFrames.exportedFrame(composition, slot.toInt(), spec)
    assertMoved(seeked, move, from, offset, earlier, later, "seek to slot $slot")
    assertMoved(forward, move, from, offset, earlier, later, "forward slot $slot")
    assertMoved(SlotFrame(written, seeked.size), move, from, offset, earlier, later, "export slot $slot")
    withClue("the seek to slot $slot read a different frame than reading forward did") {
      seeked.bytes.contentEquals(forward.bytes).shouldBeTrue()
    }
  }

  @Test
  fun `a seek into a clip slide reads the frame the export gives that slot`() =
    runTest(timeout = TIMEOUT) {
      val first = quarteredClip(listOf(RED, CYAN, GREEN, YELLOW))
      val second = quarteredClip(listOf(BLUE, WHITE, ORANGE, GREY))
      val from = TransitionEdge.Start
      val composition =
        compositionOf {
          clip(first)
          clip(second) { transitionIn(TransitionKind.Slide(from), WINDOW) }
        }
      val window = windowOf(composition, last = false)
      val outgoing = quartersOf(compositionOf { clip(first) })
      val incoming = quartersOf(compositionOf { clip(second) })

      val slots = moveSlotsOf(window, from.extentIn(CLIP_SIZE))
      listOf(slots.even, slots.odd).forEach {
        assertSlot(composition, window, Move.Slide, from, it, outgoing, incoming)
      }
    }

  @Test
  fun `a seek into the tail of a last clip pushed out reads the frame the export gives that slot`() =
    runTest(timeout = TIMEOUT) {
      val clip = quarteredClip(listOf(RED, CYAN, GREEN, YELLOW))
      val from = TransitionEdge.Bottom
      val composition =
        compositionOf {
          clip(clip) { transitionOut(TransitionKind.Push(from), WINDOW) }
          fill(Fill.Solid(FILL))
        }
      val window = windowOf(composition, last = true)
      val quarters = quartersOf(compositionOf { clip(clip) })
      val colour =
        slotFrame(composition, window.slots.last, seeked = true).at(CLIP_SIZE.width / 2, CLIP_SIZE.height / 2)

      val slots = moveSlotsOf(window, from.extentIn(CLIP_SIZE))
      listOf(slots.even, slots.odd).forEach {
        assertSlot(composition, window, Move.Push, from, it, quarters, List(QUARTERS) { colour })
      }
    }

  private companion object {
    const val RATE_VALUE = 25
    val RATE = FrameRate.of(RATE_VALUE)
    val CLIP_SIZE = Size(322, 194)
    const val SPLIT_X = 160
    const val SPLIT_Y = 96
    const val QUARTERS = 4
    val WINDOW = 480.milliseconds
    const val PLAIN_SLOT = 5L
    const val READ_TOLERANCE = 4
    const val EDGE_BAND = 3
    const val PROBE_STEP = 3
    const val BYTE_MASK = 0xFF
    const val RGB_MASK = 0xFFFFFF
    const val HEX = 16
    const val HEX_DIGITS = 6
    val RED = ArgbColor(0xFFE02020.toInt())
    val CYAN = ArgbColor(0xFF20E0E0.toInt())
    val GREEN = ArgbColor(0xFF20C040.toInt())
    val YELLOW = ArgbColor(0xFFE0E020.toInt())
    val BLUE = ArgbColor(0xFF2040E0.toInt())
    val WHITE = ArgbColor(0xFFE8E8E8.toInt())
    val ORANGE = ArgbColor(0xFFE08020.toInt())
    val GREY = ArgbColor(0xFF606060.toInt())
    val FILL = ArgbColor(0xFFFF00FF.toInt())
  }
}
