package dev.jordond.filmstrip.ffmpeg.overlay

import dev.jordond.filmstrip.color.SIXTEEN_BIT_MAX
import dev.jordond.filmstrip.color.TEN_BIT_CHROMA_MID
import dev.jordond.filmstrip.color.TEN_BIT_LUMA_FLOOR
import dev.jordond.filmstrip.color.TEN_BIT_LUMA_RANGE
import dev.jordond.filmstrip.color.TEN_TO_SIXTEEN_BITS
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.nitsFromSignal
import dev.jordond.filmstrip.color.peakNits
import dev.jordond.filmstrip.color.pqSignalFromNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.signalFromTenBitCodes
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlaneLanes
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.ffmpeg.support.HdrGrid
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.CAPABILITIES
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.FLOAT_RGBA
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.FRAME_YUV
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.FRAME_YUVA
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.GRADE_YUV
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.GRADE_YUVA
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.SIDE
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.WIDE_YUVA
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.attributes
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.RawFrame
import dev.jordond.filmstrip.ffmpeg.support.filtered
import dev.jordond.filmstrip.ffmpeg.support.flatCodes
import dev.jordond.filmstrip.ffmpeg.support.flatLight
import dev.jordond.filmstrip.ffmpeg.support.gridLight
import dev.jordond.filmstrip.ffmpeg.support.gridSamples
import dev.jordond.filmstrip.ffmpeg.support.packedShorts
import dev.jordond.filmstrip.ffmpeg.support.planarFloats
import dev.jordond.filmstrip.ffmpeg.support.planarShorts
import dev.jordond.filmstrip.ffmpeg.support.pngOf
import dev.jordond.filmstrip.ffmpeg.support.rendered
import dev.jordond.filmstrip.ffmpeg.support.withoutAlpha
import dev.jordond.filmstrip.ffmpeg.support.written
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.AuthoredColors.MID_GREEN
import dev.jordond.filmstrip.test.AuthoredColors.MID_GREY
import dev.jordond.filmstrip.test.HdrOverlayCells.WHITE
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class FfmpegOverlayHdrGraphMediaTest {
  @Test
  fun `the encode end writes each color's light at the codes the shared matrix puts it at`() {
    val misses =
      HdrTransfer.entries.flatMap { transfer ->
        val post = fragmentOn(transfer).post
        COLORS.mapNotNull { color ->
          val light = authoredHdrNits(color).map { it / transfer.peakNits }
          val source = "format=$FLOAT_RGBA,geq=r=${light[0]}:g=${light[1]}:b=${light[2]}:a=1"
          val read = flatCodes(rendered(source, post, GRADE_YUVA).withoutAlpha(GRADE_YUVA), SIDE)
          val expected = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(color)))
          miss(read, expected, "$transfer ${hex(color.argb)}")
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty().shouldBeTrue() }
  }

  @Test
  fun `the encode end lands each pixel of a ramp on the codes the shared matrix rounds it to`() {
    val cells =
      RAMP_STEPS.flatMap { nearHalves(SATURATED_SIGNAL, it) } + PRIMARY_SIGNALS.flatMap { nearHalves(it, HALF_STEP) }
    val misses =
      HdrTransfer.entries.flatMap { transfer ->
        val post = fragmentOn(transfer).post
        val nits = cells.map { transfer.nitsFromSignal(it.second) }
        val light = (0..2).map { channel -> ramp(nits.map { it[channel] / transfer.peakNits }) }
        val source = "format=$FLOAT_RGBA,geq=r='${light[0]}':g='${light[1]}':b='${light[2]}':a=1"
        val ramp = rendered(source, post, GRADE_YUVA, cells.size * CELL, CELL_HEIGHT).withoutAlpha(GRADE_YUVA)
        val read = rampCodes(ramp, cells.size)
        cells.indices.mapNotNull { cell ->
          val expected = tenBitCodesFromSignal(transfer.signalFromNits(nits[cell]))
          read[cell].firstNotNullOfOrNull { miss(it, expected, "$transfer ${cells[cell].first}") }
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty().shouldBeTrue() }
  }

  @Test
  fun `the encode end puts every pixel of an in-gamut grid on the shared matrix's codes or across a tie from them`() {
    val misses =
      HdrTransfer.entries.flatMap { transfer ->
        val whole = fragmentOn(transfer).post
        withClue("$transfer: the encode ends on ten-bit 4:4:4") {
          whole.last() shouldBe FilterNode("format", "pix_fmts" to FRAME_YUVA)
        }
        val nits = GRID.map { transfer.nitsFromSignal(it) }
        val light =
          planarFloats(
            listOf(1, 2, 0).map { channel -> nits.map { it[channel] / transfer.peakNits } } + listOf(listOf(1f)),
          )
        val read =
          gridSamples(
            RawFrame(light, FLOAT_RGBA).rendered(whole, FRAME_YUVA).withoutAlpha(FRAME_YUVA),
            GRID.size,
          )
        GRID.indices.mapNotNull { pixel ->
          val codes = IntArray(3) { read[it][pixel] }
          val signal = transfer.signalFromNits(nits[pixel])
          val expected = tenBitCodesFromSignal(signal)
          if (codes.contentEquals(expected) || acrossTies(codes, signal)) {
            null
          } else {
            miss(codes, expected, "$transfer ${GRID[pixel].toList()}")
          }
        }
      }

    withClue(reported(misses)) { misses.isEmpty().shouldBeTrue() }
  }

  @Test
  fun `a frame tagged full range comes back through both ends on the codes it holds`() {
    val misses =
      HdrTransfer.entries.flatMap { transfer ->
        val fragment = fragmentOn(transfer)
        val graph = fragment.chain + fragment.post
        val codes = COLORS.map { tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(it))) }
        val planes = (0..2).map { plane -> ramp(codes.map { it[plane].toFloat() }) }
        val drawn = "geq=lum='${planes[0]}':cb='${planes[1]}':cr='${planes[2]}'"
        val source = "format=yuv444p10le,$drawn,format=$GRADE_YUV,setrange=full"
        val ramp = rendered(source, graph, GRADE_YUVA, COLORS.size * CELL, CELL_HEIGHT).withoutAlpha(GRADE_YUVA)
        val read = rampCodes(ramp, COLORS.size)
        COLORS.indices.mapNotNull { cell ->
          read[cell].firstNotNullOfOrNull { miss(it, codes[cell], "$transfer ${hex(COLORS[cell].argb)}") }
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty().shouldBeTrue() }
  }

  @Test
  fun `the decode end reads each color's codes as the light the shared matrix decodes them to`() {
    val misses =
      HdrTransfer.entries.flatMap { transfer ->
        val chain = fragmentOn(transfer).chain
        COLORS.mapNotNull { color ->
          val codes = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(color)))
          val source = "format=yuv444p10le,geq=lum=${codes[0]}:cb=${codes[1]}:cr=${codes[2]},format=$GRADE_YUV"
          val light = flatLight(rendered(source, chain, FLOAT_RGBA).withoutAlpha(FLOAT_RGBA), SIDE)
          decodeMiss(transfer, light, codes, hex(color.argb))
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty().shouldBeTrue() }
  }

  @Test
  fun `the decode end reads every code of an in-gamut grid as the light the shared matrix decodes it to`() {
    val misses = gridDecodeMisses(tag = null)

    withClue(reported(misses)) { misses.isEmpty().shouldBeTrue() }
  }

  @Test
  fun `the decode end reads a frame tagged full range as the video range codes it holds`() {
    val misses = gridDecodeMisses(tag = FilterNode("setrange", "range" to "full"))

    withClue(reported(misses)) { misses.isEmpty().shouldBeTrue() }
  }

  @Test
  fun `the decode bound holds PQ's black and stays under twice it`() {
    val black = pqSignalFromNits(0f) * TEN_BIT_LUMA_RANGE

    withClue("PQ's black reads $black codes off, over the decode bound of $DECODE_BOUND") {
      (black <= DECODE_BOUND).shouldBeTrue()
    }
    withClue("the decode bound of $DECODE_BOUND is twice PQ's black of $black or more") {
      (DECODE_BOUND < black * 2).shouldBeTrue()
    }
  }

  private fun gridDecodeMisses(tag: FilterNode?): List<String> =
    HdrTransfer.entries.flatMap { transfer ->
      val codes = GRID.map { tenBitCodesFromSignal(transfer.signalFromNits(transfer.nitsFromSignal(it))) }
      val planes = (0..2).map { plane -> IntArray(codes.size) { codes[it][plane] } }
      val drawn = RawFrame(planarShorts(planes), FRAME_YUV, tag)
      val light = gridLight(drawn.rendered(fragmentOn(transfer).chain, FLOAT_RGBA).withoutAlpha(FLOAT_RGBA), GRID.size)
      GRID.indices.mapNotNull { pixel -> decodeMiss(transfer, light[pixel], codes[pixel], "${GRID[pixel].toList()}") }
    }

  @Test
  fun `the picture branch reads every sixteen-bit sample as the light the shared transfer decodes it to`() {
    val misses =
      HdrTransfer.entries.flatMap { transfer ->
        val chain = fragmentOn(transfer).auxInputs[0].chain
        val decode = chain.dropWhile { it.name != PlaneLanes.NAME }
        withClue("$transfer: the picture goes to float on plane lanes, read ${chain.size} nodes") {
          decode.isNotEmpty().shouldBeTrue()
        }
        val bytes = RawFrame(packedShorts(PICTURE), PICTURE_RGBA).rendered(decode, FLOAT_RGBA)
        val light = gridLight(bytes.withoutAlpha(FLOAT_RGBA), HdrGrid.PIXELS)
        light.indices.mapNotNull { pixel ->
          val read = transfer.signalFromNits(FloatArray(3) { light[pixel][it] * transfer.peakNits })
          val off = read.indices.maxOf { abs(read[it] - PICTURE[it][pixel].toFloat() / SIXTEEN_BIT_MAX) }
          val codesOff = off * TEN_BIT_LUMA_RANGE
          if (codesOff <= DECODE_BOUND) {
            null
          } else {
            "$transfer pixel $pixel read ${read.toList()} from ${PICTURE.map { it[pixel] }}, $codesOff codes off"
          }
        }
      }

    withClue(reported(misses)) { misses.isEmpty().shouldBeTrue() }
  }

  @Test
  fun `the mask branch carries every sixteen-bit alpha onto each plane as it is`() {
    val misses =
      HdrTransfer.entries.flatMap { transfer ->
        val chain = fragmentOn(transfer).auxInputs[1].chain
        withClue("$transfer: the mask goes to float on plane lanes") { chain.last().name shouldBe PlaneLanes.NAME }
        val mixer = chain.indexOfLast { it.name == "colorchannelmixer" }
        withClue("$transfer: the mask puts its alpha on every color, read ${chain.size} nodes") {
          (mixer >= 0).shouldBeTrue()
        }
        val decode = chain.drop(mixer)
        val bytes = RawFrame(packedShorts(PICTURE), PICTURE_RGBA).rendered(decode, FLOAT_RGBA)
        val read = gridLight(bytes.withoutAlpha(FLOAT_RGBA), HdrGrid.PIXELS)
        val alphas = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        read.indices.mapNotNull { pixel ->
          val alpha = PICTURE[3][pixel]
          val planes =
            (read[pixel].toList() + alphas.get(3 * HdrGrid.PIXELS + pixel)).map {
              (it * SIXTEEN_BIT_MAX).roundToInt()
            }
          if (planes.all { it == alpha }) null else "$transfer pixel $pixel read $planes, expected $alpha"
        }
      }

    withClue(reported(misses)) { misses.isEmpty().shouldBeTrue() }
  }

  private fun reported(misses: List<String>): String =
    "${misses.size} pixels off\n" + misses.take(HdrGrid.MISSES_SHOWN).joinToString("\n")

  private fun acrossTies(
    codes: IntArray,
    signal: FloatArray,
  ): Boolean {
    val near = listOf(-ENCODE_TIE, ENCODE_TIE).map { by -> FloatArray(3) { signal[it] + by * ONE_CODE[it] } }
    val tied = near.map { tenBitCodesFromSignal(it) } + listOf(tenBitCodesFromSignal(signal))
    return codes.indices.all { plane -> tied.any { it[plane] == codes[plane] } }
  }

  private fun decodeMiss(
    transfer: HdrTransfer,
    light: FloatArray,
    codes: IntArray,
    what: String,
  ): String? {
    val read = transfer.signalFromNits(FloatArray(3) { light[it] * transfer.peakNits })
    val expected = signalFromTenBitCodes(codes[0], codes[1], codes[2])
    val off = read.indices.maxOf { abs(read[it] - expected[it]) } * TEN_BIT_LUMA_RANGE
    return if (off <= DECODE_BOUND) {
      null
    } else {
      "$transfer $what read ${read.toList()}, expected ${expected.toList()} from ${codes.toList()}, $off codes off"
    }
  }

  private fun miss(
    read: IntArray,
    expected: IntArray,
    what: String,
  ): String? = if (read.contentEquals(expected)) null else "$what read ${read.toList()}, expected ${expected.toList()}"

  private fun nearHalves(
    signal: FloatArray,
    step: Float,
  ): List<Pair<String, FloatArray>> {
    val codes = tenBitCodesFromSignal(signal)
    val whole = signalFromTenBitCodes(codes[0], codes[1], codes[2])
    val perCode = signalFromTenBitCodes(codes[0] + 1, codes[1] + 1, codes[2] + 1)
    return listOf(step - NEAR_HALF, step + NEAR_HALF).map { at ->
      "${codes.toList()} step $at" to FloatArray(3) { whole[it] + at * (perCode[it] - whole[it]) }
    }
  }

  private fun ramp(values: List<Float>): String =
    values.dropLast(1).withIndex().joinToString("") { (cell, value) -> "if(lt(X,${(cell + 1) * CELL}),$value," } +
      values.last() + ")".repeat(values.size - 1)

  private fun fragmentOn(transfer: HdrTransfer): FilterFragment {
    val overlay = ImageOverlay(ImageSource.ofBytes(pngOf(WHITE.argb, OVERLAY_SIZE)), Corner.TopStart)
    val resolution = BuiltInEffectResolver().resolve(overlay, CAPABILITIES, attributes(transfer, 1.seconds))
    val resolved =
      withClue("$transfer: an opaque overlay resolves") {
        resolution.shouldBeInstanceOf<EffectResolution.Resolved>()
      }
    return resolved.effect.fragment.written()
  }

  private fun rendered(
    source: String,
    nodes: List<FilterNode>,
    format: String,
    width: Int = SIDE,
    height: Int = SIDE,
  ): ByteArray = filtered(emptyList(), "color=c=black:s=${width}x$height:r=1,$source", nodes, format)

  private fun rampCodes(
    bytes: ByteArray,
    cells: Int,
  ): List<List<IntArray>> {
    val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val width = cells * CELL
    val luma = width * CELL_HEIGHT
    val chromaWidth = width / 2
    withClue("a ten-bit 4:2:0 ramp of $cells cells") { samples.remaining() shouldBe luma + luma / 2 }

    fun at(index: Int): Int = samples.get(index).toInt() and 0xFFFF

    return (0 until cells).map { cell ->
      (0 until CELL * CELL_HEIGHT).map { pixel ->
        val x = cell * CELL + pixel % CELL
        val y = pixel / CELL
        val middle = cell * CELL + CELL / 4 + pixel % (CELL / 2)
        val chroma = y / 2 * chromaWidth + middle / 2
        intArrayOf(at(y * width + x), at(luma + chroma), at(luma + luma / 4 + chroma))
      }
    }
  }

  private fun hex(color: Int): String = color.toUInt().toString(16)

  private companion object {
    val COLORS = listOf(WHITE, MID_GREY, MID_GREEN)

    val SATURATED_SIGNAL = floatArrayOf(0.25f, 0.7f, 0.15f)
    const val HALF_STEP = 0.5f
    val RAMP_STEPS = listOf(-40.5f, -12.5f, -3.5f, HALF_STEP, 7.5f, 23.5f, 61.5f)

    val PRIMARY_SIGNALS =
      listOf(floatArrayOf(0.7f, 0.1f, 0.1f), floatArrayOf(0.1f, 0.7f, 0.1f), floatArrayOf(0.1f, 0.1f, 0.7f))
    const val NEAR_HALF = 0.02f

    const val CELL = 16
    const val CELL_HEIGHT = 2

    const val SIXTEEN_BIT_STEP = 1f / TEN_TO_SIXTEEN_BITS

    const val DECODE_BOUND = SIXTEEN_BIT_STEP / 16

    const val ENCODE_TIE = SIXTEEN_BIT_STEP / 64

    val ONE_CODE: FloatArray =
      run {
        val luma = TEN_BIT_LUMA_FLOOR + TEN_BIT_LUMA_RANGE / 2
        val grey = signalFromTenBitCodes(luma, TEN_BIT_CHROMA_MID, TEN_BIT_CHROMA_MID)
        val up = signalFromTenBitCodes(luma + 1, TEN_BIT_CHROMA_MID + 1, TEN_BIT_CHROMA_MID + 1)
        FloatArray(3) { up[it] - grey[it] }
      }

    val GRID = HdrGrid.SIGNALS

    val PICTURE: List<IntArray> =
      listOf(1, 40_503, 12_345, 54_321).mapIndexed { channel, stride ->
        IntArray(HdrGrid.PIXELS) { ((it.toLong() * stride + channel * 7_919) % (SIXTEEN_BIT_MAX + 1)).toInt() }
      }

    const val PICTURE_RGBA = "rgba64le"
  }
}
