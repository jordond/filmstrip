package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.regionAt
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_HDR_SPEC
import dev.jordond.filmstrip.ffmpeg.support.FULL_CODE
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.PAN_EXPORT_SPEC
import dev.jordond.filmstrip.ffmpeg.support.alphaAt
import dev.jordond.filmstrip.ffmpeg.support.assertRamp
import dev.jordond.filmstrip.ffmpeg.support.channelAt
import dev.jordond.filmstrip.ffmpeg.support.pqClipOfLuma
import dev.jordond.filmstrip.ffmpeg.support.proRes4444HalfClear
import dev.jordond.filmstrip.ffmpeg.support.rampClip
import dev.jordond.filmstrip.ffmpeg.support.rgbaRampClip
import dev.jordond.filmstrip.ffmpeg.support.slotTime
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class FfmpegKenBurnsFormatMediaTest {
  private val draw = FilterFrames()

  @Test
  fun `a ten bit clip lands on the region regionAt gives`() =
    runBlocking<Unit> {
      val composition = draw.composition(listOf(tenBitRamp(listOf(PAN))))
      val frames = draw.exportedFrames(composition, SLOTS, PAN_EXPORT_SPEC)

      SLOTS.zip(frames).forEach { (slot, frame) ->
        val region = PAN.regionAt(slotTime(slot), SPAN)
        for (x in COLUMNS) {
          val expected = FULL_CODE * (region.left + (x + 0.5) / SIZE.width * region.width)
          val read = frame.channelAt(SIZE.width, x, SIZE.height / 2, 0)
          withClue("slot $slot at $x read $read, expected $expected") {
            abs(read - expected).roundToInt() shouldBeLessThanOrEqual TEN_BIT_TOLERANCE
          }
        }
      }
    }

  @Test
  fun `an nv12 clip lands on the region regionAt gives`() =
    runBlocking<Unit> {
      val clip =
        draw.clipOf(
          SIZE.width,
          SIZE.height,
          { x -> doubleArrayOf(x, FLAT_GREEN, 0.5) },
          listOf(PAN),
          pixelFormat = "nv12",
          codec = "rawvideo",
        )
      val composition = draw.composition(listOf(clip))

      SLOTS.forEach { slot ->
        val region = PAN.regionAt(slotTime(slot), SPAN)
        assertRamp(draw.planesAt(composition, slot), SIZE, region, "nv12 slot $slot", FLAT_GREEN)
      }
    }

  @Test
  fun `an rgba clip lands on the region regionAt gives`() =
    runBlocking<Unit> {
      val composition = draw.composition(listOf(draw.rgbaRampClip(SIZE, listOf(PAN))))

      SLOTS.forEach { slot ->
        assertRamp(draw.planesAt(composition, slot), SIZE, PAN.regionAt(slotTime(slot), SPAN), "rgba slot $slot")
      }
    }

  @Test
  fun `a pan that starts on the whole frame leaves an rgba clip's planes within one code`() =
    runBlocking<Unit> {
      val plain = draw.planesAt(draw.composition(listOf(draw.rgbaRampClip(SIZE))), 0)
      val panned = draw.planesAt(draw.composition(listOf(draw.rgbaRampClip(SIZE, listOf(WHOLE_TO_REGION)))), 0)

      val worst =
        plain.bytes.indices.maxOf { abs((plain.bytes[it].toInt() and 0xFF) - (panned.bytes[it].toInt() and 0xFF)) }
      worst shouldBeLessThanOrEqual RGB_ENTRY_PLANE_CODES
    }

  @Test
  fun `a pan that starts on the whole frame leaves a yuv clip's first frame as it was`() =
    runBlocking<Unit> {
      val plain = draw.frames(draw.composition(listOf(draw.rampClip(SIZE))), Duration.ZERO, 1).single()
      val panned = draw.frames(draw.composition(listOf(draw.rampClip(SIZE, listOf(WHOLE_TO_REGION)))), Duration.ZERO, 1)

      assertSame(panned.single(), plain, 0)
    }

  @Test
  fun `a preview opened inside the pan lands on the region of the slot it opens on`() =
    runBlocking<Unit> {
      val composition = draw.composition(listOf(draw.rampClip(SIZE, listOf(PAN))))

      SLOTS.forEach { slot ->
        assertRamp(
          draw.planesOpenedAt(composition, slot),
          SIZE,
          PAN.regionAt(slotTime(slot), SPAN),
          "opened at slot $slot",
        )
      }
    }

  @Test
  fun `a kept hdr grade lands within a code of the region regionAt gives`() =
    runBlocking<Unit> {
      val clip = draw.pqClipOfLuma(SIZE.width, SIZE.height, { LUMA_BASE + it * LUMA_STEP }, listOf(PAN))
      val composition = draw.composition(listOf(clip))

      SLOTS.forEach { slot ->
        val region = PAN.regionAt(slotTime(slot), SPAN)
        val luma = draw.tenBitLumaAt(composition, slot, COLOR_READ_HDR_SPEC)
        for (x in COLUMNS) {
          val index = (region.left + (x + 0.5) / SIZE.width * region.width) * SIZE.width - 0.5
          val expected = LUMA_BASE + index * LUMA_STEP
          val read = luma[(SIZE.height / 2) * SIZE.width + x]
          withClue("slot $slot at $x read $read, expected $expected") {
            abs(read - expected) shouldBeLessThanOrEqual HDR_TOLERANCE
          }
        }
      }
    }

  @Test
  fun `a pan puts the alpha boundary of a half clear clip where regionAt maps it`() =
    runBlocking<Unit> {
      val clip = Clip(MediaSource.ofPath(proRes4444HalfClear(SIZE.width, SIZE.height, RED).path), effects = listOf(PAN))
      val composition = draw.composition(listOf(clip))
      val span = TimeRange.of(Duration.ZERO, 1.seconds)

      ALPHA_SLOTS.forEach { slot ->
        val region = PAN.regionAt(slotTime(slot), span)
        val alpha = draw.alphaAt(composition, slot)
        val row = alpha.copyOfRange((SIZE.height / 2) * SIZE.width, (SIZE.height / 2 + 1) * SIZE.width)
        val opaque = row.sumOf { it.toDouble() } / FULL_CODE
        val expected = ((HALF - region.left) / region.width).coerceIn(0f, 1f) * SIZE.width
        withClue("slot $slot read $opaque opaque columns, expected $expected") {
          abs(opaque - expected) shouldBeLessThanOrEqual PAN_EDGE_PIXELS
        }
      }
    }

  @Test
  fun `a vertical edge at a two times zoom puts its chroma edge where regionAt maps it`() =
    runBlocking<Unit> {
      val clip = draw.clipOf(SIZE.width, SIZE.height, { x -> if (x < HALF) RED_PIXEL else BLUE_PIXEL }, listOf(ZOOM))
      val frame = draw.planesAt(draw.composition(listOf(clip)), 0)
      val row = SIZE.height / 2
      val region = ZOOM.regionAt(slotTime(0), SPAN)
      val expected = ((HALF - region.left) / region.width) * SIZE.width
      val lumaRed = frame.luma(2, row).toDouble()
      val lumaBlue = frame.luma(SIZE.width - 3, row).toDouble()
      val crRed = frame.cr(1, row / 2).toDouble()
      val crBlue = frame.cr(SIZE.width / 2 - 2, row / 2).toDouble()
      val lumaEdge = (0 until SIZE.width).sumOf { (frame.luma(it, row) - lumaBlue) / (lumaRed - lumaBlue) }
      val chromaEdge =
        2 * (0 until SIZE.width / 2).sumOf { (frame.cr(it, row / 2) - crBlue) / (crRed - crBlue) }

      withClue("regionAt maps the edge to $expected, luma edge at $lumaEdge, chroma edge at $chromaEdge") {
        abs(lumaEdge - expected) shouldBeLessThanOrEqual CHROMA_EDGE_PIXELS
        abs(chromaEdge - expected) shouldBeLessThanOrEqual CHROMA_EDGE_PIXELS
      }
    }

  private fun assertSame(
    panned: ByteArray,
    plain: ByteArray,
    codes: Int,
  ) {
    val differing = panned.indices.count { panned[it] != plain[it] }
    val worst = panned.indices.maxOf { abs((panned[it].toInt() and 0xFF) - (plain[it].toInt() and 0xFF)) }
    withClue("$differing of ${plain.size} values differ by up to $worst") { worst shouldBeLessThanOrEqual codes }
  }

  private fun tenBitRamp(effects: List<EffectSpec>): Clip =
    draw.clipOf(SIZE.width, SIZE.height, { x -> doubleArrayOf(x, 0.3, 0.5) }, effects, pixelFormat = "yuv420p10le")

  private companion object {
    val SIZE = Size(160, 90)
    val PAN = KenBurns(NormalizedRect(0.05f, 0.1f, 0.65f, 0.7f), NormalizedRect(0.4f, 0.3f, 0.95f, 0.85f))
    val WHOLE_TO_REGION = KenBurns(NormalizedRect.Full, NormalizedRect(0.3f, 0.3f, 0.8f, 0.8f))
    val SPAN = TimeRange.of(Duration.ZERO, 2.seconds)
    val SLOTS = listOf(24, 30, 36)
    val ALPHA_SLOTS = listOf(12, 15, 18)
    val COLUMNS = listOf(12, 40, 80, 120, 148)
    val RED = Triple(220, 60, 40)
    val ZOOM =
      KenBurns(NormalizedRect(0.253125f, 0.25f, 0.753125f, 0.75f), NormalizedRect(0.253125f, 0.25f, 0.753125f, 0.75f))
    val RED_PIXEL = doubleArrayOf(1.0, 0.0, 0.0)
    val BLUE_PIXEL = doubleArrayOf(0.0, 0.0, 1.0)
    const val HALF = 0.5f
    const val FLAT_GREEN = 0.3
    const val CHROMA_EDGE_PIXELS = 0.1
    const val TEN_BIT_TOLERANCE = 6
    const val RGB_ENTRY_PLANE_CODES = 1
    const val HDR_TOLERANCE = 1.0
    const val LUMA_BASE = 64
    const val LUMA_STEP = 4
    const val PAN_EDGE_PIXELS = 1.0
  }
}
