package dev.jordond.filmstrip.effects.filters.film

import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.LiveInput
import dev.jordond.filmstrip.effect.exactCrop
import dev.jordond.filmstrip.effects.filters.internal.GlowGraph
import dev.jordond.filmstrip.effects.filters.internal.HASH_RANGE
import dev.jordond.filmstrip.effects.filters.internal.HashExpression
import dev.jordond.filmstrip.effects.filters.internal.WIDE_FORMAT
import dev.jordond.filmstrip.geometry.Size
import kotlin.math.PI
import kotlin.math.min

internal fun leakStep(frame: Size): Int =
  (min(frame.width, frame.height) / LEAK_RASTER_SAMPLES).coerceIn(1, LEAK_RASTER_STEP)

internal fun leakRaster(frame: Size): Size {
  val step = leakStep(frame)
  return Size(
    (frame.width + step - 1) / step + 2 * LEAK_RASTER_MARGIN,
    (frame.height + step - 1) / step + 2 * LEAK_RASTER_MARGIN,
  )
}

internal fun leakSampleAt(
  index: Int,
  pixels: Int,
  step: Int,
): Double = (index - LEAK_RASTER_MARGIN + 0.5) * step / pixels

internal class LeakPlanes(
  frame: Size,
  private val seed: Int,
  private val leak: Double,
) {
  private val raster = leakRaster(frame)
  private val step = leakStep(frame)
  private val across = DoubleArray(raster.width) { leakSampleAt(it, frame.width, step) }
  private val down = DoubleArray(raster.height) { leakSampleAt(it, frame.height, step) }
  private val aspect = frame.width.toDouble() / frame.height

  fun at(tick: Int): ByteArray {
    val band = raster.width * raster.height
    val plane = ByteArray(band * LEAK_BANDS)
    for (y in 0 until raster.height) {
      for (x in 0 until raster.width) {
        val light = FilmLeak.leakAt(across[x], down[y], aspect, tick, seed, leak)
        val at = y * raster.width + x
        for (channel in 0 until LEAK_BANDS) {
          plane[channel * band + at] = (0.5 + LEAK_FULL_SCALE * light[channel]).toInt().toByte()
        }
      }
    }
    return plane
  }
}

internal object FilmLeakGraph {
  fun drawnMap(
    params: FilmParams,
    frame: Size,
    clock: String,
  ): List<FilterBranch> {
    val raster = leakRaster(frame)
    val plane = { channel: Int -> leakPlane(params, frame, channel) }
    val draw =
      listOf(
        sizedTo(raster, frame),
        FilterNode("format", "pix_fmts" to MAP_FORMAT),
        FilterNode("geq", "r" to plane(RED), "g" to plane(GREEN), "b" to plane(BLUE)),
      )
    return listOf(FilterBranch(listOf(clock), draw, listOf(MAP)))
  }

  fun liveMap(
    params: FilmParams,
    frame: Size,
    clock: String,
  ): Pair<LiveInput, List<FilterBranch>> {
    val raster = leakRaster(frame)
    val input =
      LiveInput(
        pad = PLANE,
        width = raster.width,
        height = raster.height * LEAK_BANDS,
        ticksPerSecond = GRAIN_TICK_RATE,
        key = "film.leak.${params.seed}.${params.leak}.${frame.width}x${frame.height}",
        planeAt = LeakPlanes(frame, params.seed, params.leak)::at,
        tickOpening = FilmSignal::grainTickOpening,
      )
    val bands = listOf("leakRed", "leakGreen", "leakBlue")
    val band = { index: Int ->
      FilterBranch(
        listOf("${bands[index]}In"),
        listOf(exactCrop(raster.width, raster.height, 0, index * raster.height)),
        listOf(bands[index]),
      )
    }
    val joined =
      FilterNode(
        "mergeplanes",
        *(0 until LEAK_BANDS).flatMap { listOf("map${it}s" to "$it", "map${it}p" to "0") }.toTypedArray(),
        "format" to MAP_FORMAT,
      )
    val timed = listOf(sizedTo(raster, frame), FilterNode("format", "pix_fmts" to MAP_FORMAT))
    val held = FilterNode("lut2", "shortest" to "1", "c0" to "y", "c1" to "y", "c2" to "y")
    return input to
      listOf(
        FilterBranch(listOf(PLANE), listOf(FilterNode("extractplanes", "planes" to "y")), listOf("leakBands")),
        FilterBranch(listOf("leakBands"), emptyList(), bands.map { "${it}In" }),
        band(RED),
        band(GREEN),
        band(BLUE),
        FilterBranch(listOf(bands[GREEN], bands[BLUE], bands[RED]), listOf(joined), listOf("leakJoined")),
        FilterBranch(listOf(clock), timed, listOf("leakClock")),
        FilterBranch(listOf("leakClock", "leakJoined"), listOf(held), listOf(MAP)),
      )
  }

  fun screened(
    frame: Size,
    reads: String,
    after: List<FilterNode>,
    writes: String,
  ): List<FilterBranch> {
    val raster = leakRaster(frame)
    val step = leakStep(frame)
    val mask =
      listOf(
        FilterNode("format", "pix_fmts" to WIDE_FORMAT),
        FilterNode("scale", "w" to "${raster.width * step}", "h" to "${raster.height * step}", "flags" to "bilinear"),
        exactCrop(frame.width, frame.height, LEAK_RASTER_MARGIN * step, LEAK_RASTER_MARGIN * step),
        GlowGraph.maskOf(),
      )
    return GlowGraph.screened(reads, MAP, mask, after, writes)
  }

  fun leakPlane(
    params: FilmParams,
    frame: Size,
    channel: Int,
    tick: String = FilmExpressions.clockTick,
  ): String {
    val hash = HashExpression(params.seed)
    val step = leakStep(frame)
    val aspect = frame.width.toDouble() / frame.height
    val spot = { index: Int ->
      val x = FIRST_REGISTER + index * SPOT_REGISTERS
      val y = x + 1
      val radius = x + 2
      val gain = x + 3
      val clock = "($tick+${index * LEAK_STAGGER_TICKS})"
      val draw = { pass: Int -> "(${hash.hash(pass, "ld($gain)", "$index")})/$HASH_RANGE" }
      val tint =
        LEAK_TINTS.indices.joinToString("+") { "eq(ld(0),$it)*${LEAK_TINTS[it][channel]}" }
      val wave = "sin($PI*($clock-ld($gain)*$LEAK_RUN_TICKS)/$LEAK_RUN_TICKS)"
      listOf(
        "st($gain,floor($clock/$LEAK_RUN_TICKS))",
        "st($x,floor(${draw(PASS_LEAK_EDGE)}*$LEAK_EDGES))",
        "st($y,${draw(PASS_LEAK_PLACE)})",
        "st($radius,$LEAK_RADIUS_MIN+${LEAK_RADIUS_MAX - LEAK_RADIUS_MIN}*${draw(PASS_LEAK_RADIUS)})",
        "st(0,ld($x))",
        "st($x,if(eq(ld(0),$LEAK_EDGE_LEFT),0,if(eq(ld(0),$LEAK_EDGE_RIGHT),1,ld($y))))",
        "st($y,if(lte(ld(0),$LEAK_EDGE_RIGHT),ld($y),0))",
        "st(0,floor(${draw(PASS_LEAK_TINT)}*${LEAK_TINTS.size}))",
        "st($gain,$LEAK_LEVEL*${params.leak}*pow($wave,2)*($tint))",
      ).joinToString(";")
    }
    val lit = { index: Int ->
      val x = FIRST_REGISTER + index * SPOT_REGISTERS
      val across = "(${sampleAt("X", frame.width, step)}-ld($x))*$aspect"
      val down = "(${sampleAt("Y", frame.height, step)}-ld(${x + 1}))"
      "st(0,clip(hypot($across,$down)/ld(${x + 2}),0,1));st(0,1-ld(0)*ld(0)*(3-2*ld(0)));ld(${x + 3})*ld(0)*ld(0)"
    }
    val row = "if(X,0,${(0 until LEAK_SPOTS).joinToString(";") { spot(it) }})"
    val light = (0 until LEAK_SPOTS).joinToString(";") { "st(1,${if (it == 0) "" else "ld(1)+"}(${lit(it)}))" }
    return "$row;$light;floor(0.5+$LEAK_FULL_SCALE*min(1,ld(1)))"
  }

  private fun sizedTo(
    raster: Size,
    frame: Size,
  ): FilterNode =
    if (raster.width <= frame.width && raster.height <= frame.height) {
      exactCrop(raster.width, raster.height)
    } else {
      FilterNode("scale", "w" to "${raster.width}", "h" to "${raster.height}", "flags" to "neighbor")
    }

  private fun sampleAt(
    index: String,
    pixels: Int,
    step: Int,
  ): String = "($index-$LEAK_RASTER_MARGIN+0.5)*$step/$pixels"

  const val MAP = "leakMap"
  private const val PLANE = "leakPlane"
  private const val MAP_FORMAT = "gbrp"
  private const val RED = 0
  private const val GREEN = 1
  private const val BLUE = 2
  private const val FIRST_REGISTER = 2
  private const val SPOT_REGISTERS = 4
}

private const val LEAK_RASTER_STEP = 8
private const val LEAK_RASTER_SAMPLES = 45
private const val LEAK_RASTER_MARGIN = 1
private const val LEAK_BANDS = 3
private const val LEAK_FULL_SCALE = 255
