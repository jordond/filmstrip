package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.blurPlane
import dev.jordond.filmstrip.color.nitsFromSignal
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.signalFromTenBitCodes
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.HevcAlphaClips
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.geometry.blendOverFill
import dev.jordond.filmstrip.transform.internal.geometry.blurPlan
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleSourceAlphaHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a half transparent clip over a solid fill reads the shared blend`() =
    runTest(timeout = TIMEOUT) {
      val fill = Fill.Solid(SLATE)
      val opaque = exported(AlphaClips.OPAQUE, fill).average(LEFT_AT, MID_ROW)
      val clear = exported(AlphaClips.CLEAR, fill).average(LEFT_AT, MID_ROW)
      val half = exported(AlphaClips.HALF, fill).average(LEFT_AT, MID_ROW)

      withClue("the fill has to differ from the source or this cannot tell a blend from no blend") {
        distance(clear, opaque) shouldBeGreaterThan MIN_COVER_GAP
      }
      assertBlend(half, opaque, clear, FILL_CODE_TOLERANCE)
    }

  @Test
  fun `a half transparent hevc clip over a solid fill reads the shared blend`() =
    runTest(timeout = TIMEOUT) {
      val fill = Fill.Solid(SLATE)
      val opaque = exported(HevcAlphaClips.OPAQUE, fill).average(LEFT_AT, MID_ROW)
      val clear = exported(HevcAlphaClips.CLEAR, fill).average(LEFT_AT, MID_ROW)
      val half = exported(HevcAlphaClips.HALF, fill).average(LEFT_AT, MID_ROW)

      withClue("the fill has to differ from the source or this cannot tell a blend from no blend") {
        distance(clear, opaque) shouldBeGreaterThan MIN_COVER_GAP
      }
      assertBlend(half, opaque, clear, FILL_CODE_TOLERANCE)
    }

  @Test
  fun `a hevc clip written with an alpha layer probes as alpha`() =
    runTest(timeout = TIMEOUT) {
      val probed =
        withContext(Dispatchers.Default) {
          filmstrip.probe(MediaSource.ofBytes(Base64.decode(HevcAlphaClips.HALF)))
        }

      val video =
        probed
          .shouldBeInstanceOf<ProbeResult.Success>()
          .info.video
          .shouldNotBeNull()
      video.hasAlpha.shouldBeTrue()
      video.codec.kind shouldBe CodecKind.Hevc
    }

  @Test
  fun `a half transparent clip over a blurred fill reads the shared blend of its own cover`() =
    runTest(timeout = TIMEOUT) {
      val fill = Fill.Blurred(radius = RADIUS, dim = 0f)
      val opaque = exported(AlphaClips.OPAQUE, fill)
      val half = exported(AlphaClips.HALF, fill)
      val size = Size(opaque.width, opaque.height)
      val sigma = fill.blurPlan(size).let { it.sigmaPx / it.width }
      val left = opaque.average(LEFT_AT, MID_ROW)
      val right = opaque.average(RIGHT_AT, MID_ROW)

      for (at in listOf(LEFT_AT, RIGHT_AT)) {
        val cover =
          listOf(left.first to right.first, left.second to right.second, left.third to right.third).map { (l, r) ->
            val plane =
              DoubleArray(size.width * size.height) {
                (if (it % size.width < size.width / 2) l else r) /
                  MAX_CODE
              }
            val blurred = blurPlane(plane, DoubleArray(plane.size) { 1.0 }, size.width, size.height, sigma)
            (blurred[(MID_ROW * size.height).toInt() * size.width + (at * size.width).toInt()] * MAX_CODE).roundToInt()
          }
        val source = opaque.average(at, MID_ROW)
        withClue("the cover has to differ from the source or this cannot tell a blend from no blend") {
          abs(cover[0] - source.first) shouldBeGreaterThan MIN_COVER_GAP
        }
        withClue("at $at, left $left, right $right") {
          assertBlend(half.average(at, MID_ROW), source, Triple(cover[0], cover[1], cover[2]), FILL_CODE_TOLERANCE)
        }
      }
    }

  @Test
  fun `a clip with a clear half is covered by a blur weighted by its alpha`() =
    runTest(timeout = TIMEOUT) {
      val fill = Fill.Blurred(radius = CLEAR_RADIUS, dim = 0f)
      val opaque = exported(AlphaClips.OPAQUE, fill)
      val drawn = exported(AlphaClips.HALF_CLEAR, fill)
      val size = Size(drawn.width, drawn.height)
      val sigma = fill.blurPlan(size).let { it.sigmaPx / it.width }
      val alpha = DoubleArray(size.width * size.height) { if (it % size.width < size.width / 2) 1.0 else 0.0 }
      val source = opaque.average(LEFT_AT, MID_ROW)

      for (at in listOf(CLEAR_AT, NEAR_EDGE_AT, OPAQUE_EDGE_AT)) {
        val cover =
          listOf(source.first, source.second, source.third).map { level ->
            val plane = DoubleArray(alpha.size) { if (alpha[it] > 0.0) level.toDouble() else 0.0 }
            blurPlane(plane, alpha, size.width, size.height, sigma)[
              (MID_ROW * size.height).toInt() * size.width + (at * size.width).toInt(),
            ].roundToInt()
          }
        val read = drawn.average(at, MID_ROW)
        assertWithin(read, Triple(cover[0], cover[1], cover[2]), "at $at", FILL_CODE_TOLERANCE)
      }
    }

  @Test
  fun `a half transparent clip on a kept grade blends over a fill in display light`() =
    runTest(timeout = TIMEOUT) {
      listOf(
        Triple(HdrTransfer.Pq, HdrAlphaClips.PQ_OPAQUE, HdrAlphaClips.PQ_HALF),
        Triple(HdrTransfer.Hlg, HdrAlphaClips.HLG_OPAQUE, HdrAlphaClips.HLG_HALF),
      ).forEach { (transfer, opaque, half) ->
        val source = exportedHdr(opaque).codesAt(CLIP_AT, MID_ROW).toIntArray()
        val read = exportedHdr(half).codesAt(CLIP_AT, MID_ROW).toIntArray()
        val sourceNits = transfer.nitsFromSignal(signalFromTenBitCodes(source[0], source[1], source[2]))
        val light =
          OverlayPixels.hdrSourceOver(authoredHdrNits(HDR_FILL), sourceNits, HALF_ALPHA / MAX_CODE.toFloat())
        val expected = tenBitCodesFromSignal(transfer.signalFromNits(light))
        val fillCodes = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(HDR_FILL)))
        val signalBlend = IntArray(3) { blendOverFill(source[it], HALF_ALPHA, fillCodes[it]) }

        withClue("$transfer read ${read.toList()} against the light blend ${expected.toList()}") {
          read.indices.all { abs(read[it] - expected[it]) <= HDR_CODE_TOLERANCE }.shouldBeTrue()
        }
        withClue("$transfer signal blend ${signalBlend.toList()} sits too near ${expected.toList()} to tell apart") {
          expected.indices.maxOf { abs(expected[it] - signalBlend[it]) } shouldBeGreaterThan 2 * HDR_CODE_TOLERANCE
        }
      }
    }

  private fun assertBlend(
    read: Triple<Int, Int, Int>,
    source: Triple<Int, Int, Int>,
    fill: Triple<Int, Int, Int>,
    tolerance: Int,
  ) {
    val expected =
      Triple(
        blendOverFill(source.first, HALF_ALPHA, fill.first),
        blendOverFill(source.second, HALF_ALPHA, fill.second),
        blendOverFill(source.third, HALF_ALPHA, fill.third),
      )
    assertWithin(read, expected, "source $source, fill $fill", tolerance)
  }

  private fun assertWithin(
    read: Triple<Int, Int, Int>,
    expected: Triple<Int, Int, Int>,
    context: String,
    tolerance: Int,
  ) {
    val off =
      maxOf(
        abs(read.first - expected.first),
        abs(read.second - expected.second),
        abs(read.third - expected.third),
      )
    withClue("$context, read $read, expected $expected, off by $off") { off shouldBeLessThanOrEqual tolerance }
  }

  private suspend fun exported(
    clip: String,
    fill: Fill,
  ): FrameProbe {
    val composition: Composition =
      compositionOf {
        clip(MediaSource.ofBytes(Base64.decode(clip)))
        fill(fill)
      }
    val output = TestScratch.directory + "filmstrip-apple-source-alpha-${clip.hashCode()}-${fill.hashCode()}.mp4"
    NSFileManager.defaultManager.removeItemAtPath(output, error = null)
    withContext(Dispatchers.Default) {
      when (
        val finished =
          filmstrip
            .export(
              composition,
              ExportSpec(videoRate = VideoRate.Fixed(COLOR_READ_BITRATE)),
              MediaSink.ofPath(output),
            ).toList()
            .last()
      ) {
        is ExportStatus.Failure -> error(finished.error.message)
        else -> finished.shouldBeInstanceOf<ExportStatus.Success>()
      }
    }
    return codesOf(output).also { NSFileManager.defaultManager.removeItemAtPath(output, error = null) }
  }

  private suspend fun exportedHdr(clip: String): HdrFrameProbe {
    val composition: Composition =
      compositionOf {
        clip(MediaSource.ofBytes(Base64.decode(clip)))
        fill(Fill.Solid(HDR_FILL))
      }
    val output = TestScratch.directory + "filmstrip-apple-hdr-source-alpha-${clip.hashCode()}.mp4"
    NSFileManager.defaultManager.removeItemAtPath(output, error = null)
    try {
      withContext(Dispatchers.Default) {
        when (
          val finished =
            filmstrip
              .export(
                composition,
                ExportSpec(hdr = HdrMode.KeepHdr, videoRate = VideoRate.Fixed(COLOR_READ_BITRATE)),
                MediaSink.ofPath(output),
              ).toList()
              .last()
        ) {
          is ExportStatus.Failure -> error(finished.error.message)
          else -> finished.shouldBeInstanceOf<ExportStatus.Success>()
        }
      }
      return hdrFrameOf(output) ?: error("could not decode the export at $output")
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(output, error = null)
    }
  }

  private companion object {
    val TIMEOUT = 2.seconds * 60
    val SLATE = ArgbColor(0xFF2F4F6F)
    val HDR_FILL = ArgbColor(0xFF303030)
    const val HDR_CODE_TOLERANCE = 4
    const val CLIP_AT = 0.5f
    const val HALF_ALPHA = 128
    const val RADIUS = 0.5f
    const val LEFT_AT = 0.25f
    const val CLEAR_AT = 0.75f
    const val NEAR_EDGE_AT = 0.6f
    const val OPAQUE_EDGE_AT = 0.4f
    const val CLEAR_RADIUS = 0.25f
    const val RIGHT_AT = 0.75f
    const val MID_ROW = 0.5f
    const val MIN_COVER_GAP = 12
    const val MAX_CODE = 255.0
  }
}
