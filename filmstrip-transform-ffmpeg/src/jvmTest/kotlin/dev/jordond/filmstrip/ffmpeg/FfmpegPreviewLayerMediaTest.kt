package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.internal.preview.FfmpegPreviewStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.support.flatClip
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegPreviewLayerMediaTest : FfmpegPreviewCase() {
  private val spec = ExportSpec().withFrameRate(RATE)
  private val under = MediaSource.ofPath(flatClip(RED, 2.seconds, CLIP_SIZE, RATE_VALUE).absolutePath)
  private val over = MediaSource.ofPath(flatClip(CYAN, 1.seconds, CLIP_SIZE, RATE_VALUE).absolutePath)

  private val layered: Composition =
    compositionOf {
      clip(under)
      track {
        start(LAYER_START)
        placement(RECT, 0.5f)
        clip(over)
      }
    }

  private suspend fun slotFrame(
    slot: Long,
    seeked: Boolean,
  ): ByteArray {
    val result = engine.openPreview(layered, spec, at = outputSlotTime(if (seeked) slot else 0, RATE))
    val opened =
      result as? PreviewStreamResult.Opened
        ?: fail("the preview was refused: ${(result as PreviewStreamResult.Refused).error}")
    val stream = opened.stream.shouldBeInstanceOf<FfmpegPreviewStream>()
    return try {
      val landed = outputSlotOf(stream.startPosition, RATE)
      val frames = (slot - landed).toInt() + 1
      withClue("the pump ran out") { List(frames) { stream.next().shouldNotBeNull() }.last() }
    } finally {
      stream.close()
    }
  }

  private fun rgbAt(
    frame: ByteArray,
    x: Int,
    y: Int,
  ): List<Int> {
    val offset = (y * CLIP_SIZE.width + x) * CHANNELS
    return (0 until RGB).map { frame[offset + it].toInt() and BYTE_MASK }
  }

  private fun assertClose(
    read: List<Int>,
    expected: List<Int>,
    what: String,
  ) {
    withClue("$what read $read against $expected") {
      read.zip(expected).forEach { (a, b) -> (abs(a - b) <= READ_TOLERANCE).shouldBeTrue() }
    }
  }

  @Test
  fun `a seek to a layer slot lands and reads its pixels like the export`() =
    runTest(timeout = TIMEOUT) {
      val insideAt =
        Pair(
          ((RECT.left + RECT.right) / 2 * CLIP_SIZE.width).toInt(),
          ((RECT.top + RECT.bottom) / 2 * CLIP_SIZE.height).toInt(),
        )
      val outside = Pair(CLIP_SIZE.width / 8, CLIP_SIZE.height * 7 / 8)
      val layerSlot = outputSlotOf(LAYER_START, RATE) + LAYER_SLOTS_IN
      val beforeSlot = outputSlotOf(LAYER_START, RATE) - LAYER_SLOTS_IN

      listOf(beforeSlot, layerSlot).forEach { slot ->
        val seeked = slotFrame(slot, seeked = true)
        val forward = slotFrame(slot, seeked = false)
        val written = filterFrames.exportedFrame(layered, slot.toInt(), spec)
        listOf(insideAt, outside).forEach { (x, y) ->
          assertClose(rgbAt(seeked, x, y), rgbAt(written, x, y), "the seek to slot $slot at ($x,$y)")
          assertClose(rgbAt(forward, x, y), rgbAt(written, x, y), "the forward read of slot $slot at ($x,$y)")
        }
      }

      val drawn = slotFrame(layerSlot, seeked = true)
      val bare = slotFrame(beforeSlot, seeked = true)
      val moved = rgbAt(drawn, insideAt.first, insideAt.second).zip(rgbAt(bare, insideAt.first, insideAt.second))
      withClue("the layer drew nothing inside its rect at slot $layerSlot") {
        moved.maxOf { (a, b) -> abs(a - b) } shouldBeGreaterThan READ_TOLERANCE * 4
      }
    }

  private companion object {
    const val RATE_VALUE = 25
    val RATE = FrameRate.of(RATE_VALUE)
    val CLIP_SIZE = Size(320, 192)
    val LAYER_START = 600.milliseconds
    const val LAYER_SLOTS_IN = 6L
    val RECT = NormalizedRect(0.55f, 0.1f, 0.95f, 0.4f)
    const val READ_TOLERANCE = 4
    const val RGB = 3
    const val BYTE_MASK = 0xFF
    val RED = ArgbColor(0xFFE02020.toInt())
    val CYAN = ArgbColor(0xFF20E0E0.toInt())
  }
}
