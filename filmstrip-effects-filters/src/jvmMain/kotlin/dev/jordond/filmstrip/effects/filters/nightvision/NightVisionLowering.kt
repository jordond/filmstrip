package dev.jordond.filmstrip.effects.filters.nightvision

import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.LiveBranches
import dev.jordond.filmstrip.effect.LiveInput
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effects.GainMaps
import dev.jordond.filmstrip.effects.LutTable
import dev.jordond.filmstrip.effects.RgbRoundTrip
import dev.jordond.filmstrip.effects.filters.film.FilmSignal
import dev.jordond.filmstrip.effects.filters.film.GRAIN_REACH
import dev.jordond.filmstrip.effects.filters.film.GRAIN_TICK_RATE
import dev.jordond.filmstrip.effects.filters.film.GrainPlanes
import dev.jordond.filmstrip.effects.filters.film.MID_SCALE
import dev.jordond.filmstrip.effects.filters.film.grainMap
import dev.jordond.filmstrip.effects.filters.film.grainRaster
import dev.jordond.filmstrip.effects.filters.film.widen
import dev.jordond.filmstrip.effects.filters.internal.KB
import dev.jordond.filmstrip.effects.filters.internal.KR
import dev.jordond.filmstrip.geometry.Size

internal fun nightVisionFragment(
  nightVision: NightVision,
  frame: Size,
): FilterFragment {
  val params = NightVisionParams.of(nightVision)
  val phosphor = PHOSPHOR
  val vignette =
    GainMaps.of(NightVisionVignette, frame) { x, y ->
      NightVisionSignal.vignetteAt(x, y, frame.width.toDouble() / frame.height)
    }
  val drawn =
    listOf(
      FilterBranch(listOf(FilterBranch.INPUT), RgbRoundTrip.opening(), listOf(CODES)),
      FilterBranch(listOf(CODES), emptyList(), listOf(FRAME_CODES, GRAIN_CODES)),
      FilterBranch(listOf(GRAIN_CODES), grainMap(frame, params.seed) + grainToWide(), listOf(GRAIN)),
    ) + look(FRAME_CODES, params, phosphor, vignette, stopsWithFrame = false)
  return FilterFragment(
    readsCompositionClock = true,
    branches = drawn,
    sidecars = listOf(phosphor, vignette),
    live = liveGrain(frame, params, look(CODES, params, phosphor, vignette, stopsWithFrame = true)),
  )
}

private fun look(
  reads: String,
  params: NightVisionParams,
  phosphor: Sidecar,
  vignette: Sidecar,
  stopsWithFrame: Boolean,
): List<FilterBranch> {
  val noise = params.noise * WIDE_FULL / GRAIN_REACH
  val delta = "(floor(val/$WIDE_PER_BYTE)-$MID_SCALE)*$noise"
  val stops = if (stopsWithFrame) listOf("shortest" to "1") else emptyList()
  val mix = 1.0 - params.intensity
  return listOf(
    FilterBranch(listOf(reads), RgbRoundTrip.toRgb() + format(WIDE_RGBA), listOf(WIDE)),
    FilterBranch(listOf(WIDE), emptyList(), listOf(KEPT, LUMA_IN)),
    FilterBranch(listOf(LUMA_IN), listOf(lumaEverywhere(), format(WIDE_RGBA)), listOf(LUMA)),
    FilterBranch(listOf(GRAIN), emptyList(), listOf(RISES_IN, FALLS_IN)),
    FilterBranch(listOf(RISES_IN), listOf(onColour("max($delta,0)")), listOf(RISES)),
    FilterBranch(listOf(FALLS_IN), listOf(onColour("ceil(max(-$delta,0))")), listOf(FALLS)),
    FilterBranch(listOf(LUMA, RISES), listOf(blend("addition", stops), format(WIDE_RGBA)), listOf(RISEN)),
    FilterBranch(listOf(RISEN, FALLS), listOf(blend("subtract", stops), format(WIDE_RGBA)), listOf(NOISY)),
    FilterBranch(
      listOf(NOISY),
      listOf(FilterNode("lut1d", "file" to phosphor.placeholder, "interp" to "linear"), format(WIDE_RGBA)),
      listOf(GLOW),
    ),
    FilterBranch(
      emptyList(),
      GainMaps.read(vignette) + format(WIDE_GRAY) + onEveryPlane(),
      listOf(GAIN),
    ),
    FilterBranch(listOf(GLOW, GAIN), listOf(blend("multiply"), format(WIDE_RGBA)), listOf(LIT)),
    FilterBranch(listOf(KEPT), listOf(RgbRoundTrip.toCodeStarts()), listOf(KEPT_CODES)),
    FilterBranch(
      listOf(KEPT_CODES, LIT),
      listOf(
        blend("normal", COLOUR_PLANES.map { "c${it}_opacity" to "$mix" }),
        RgbRoundTrip.toCodeStarts(),
        format(RGB_FORMAT),
      ) + RgbRoundTrip.toCodes(),
      listOf(OUT),
    ),
  )
}

private fun blend(
  mode: String,
  options: List<Pair<String, String>> = emptyList(),
): FilterNode = FilterNode("blend", *(options + COLOUR_PLANES.map { "c${it}_mode" to mode }).toTypedArray())

private fun onColour(expression: String): FilterNode =
  FilterNode("lutrgb", *listOf("r", "g", "b").map { it to expression }.toTypedArray())

private fun liveGrain(
  frame: Size,
  params: NightVisionParams,
  look: List<FilterBranch>,
): LiveBranches {
  val raster = grainRaster(frame)
  return LiveBranches(
    inputs =
      listOf(
        LiveInput(
          pad = GRAIN_PLANE,
          width = raster.width,
          height = raster.height,
          ticksPerSecond = GRAIN_TICK_RATE,
          key = "nightvision.grain.${params.seed}",
          planeAt = GrainPlanes(raster.width, raster.height, params.seed)::at,
          tickOpening = FilmSignal::grainTickOpening,
        ),
      ),
    branches =
      listOf(
        FilterBranch(listOf(FilterBranch.INPUT), RgbRoundTrip.opening(), listOf(CODES)),
        FilterBranch(listOf(GRAIN_PLANE), raster.widen(frame) + grainToWide(), listOf(GRAIN)),
      ) + look,
  )
}

private fun grainToWide(): List<FilterNode> =
  listOf(format(GRAIN_FORMATS), FilterNode("extractplanes", "planes" to "y"), format(WIDE_GRAY), onEveryPlane())

private fun lumaEverywhere(): FilterNode {
  val widened = WIDE_PER_CODE.toDouble() / WIDE_PER_BYTE
  val (red, green, blue) = listOf(KR, 1.0 - KR - KB, KB).map { it * widened }
  val rows = listOf("r", "g", "b")
  return FilterNode(
    "colorchannelmixer",
    *rows
      .flatMap { row -> listOf("${row}r" to "$red", "${row}g" to "$green", "${row}b" to "$blue") }
      .toTypedArray(),
  )
}

private val PHOSPHOR: Sidecar by lazy {
  val params = NightVisionParams.at(intensity = 1.0)
  val steps = List(PHOSPHOR_STEPS) { NightVisionSignal.phosphor(it.toDouble() / (PHOSPHOR_STEPS - 1), params) }
  val atCodeStarts = WIDE_PER_BYTE.toDouble() / WIDE_PER_CODE
  LutTable(List(RGB) { channel -> DoubleArray(PHOSPHOR_STEPS) { steps[it][channel] * atCodeStarts } }).sidecar
}

private data object NightVisionVignette

private fun onEveryPlane(): FilterNode =
  FilterNode(
    "mergeplanes",
    *(0 until RGBA_PLANES).flatMap { listOf("map${it}s" to "0", "map${it}p" to "0") }.toTypedArray(),
    "format" to WIDE_RGBA,
  )

private fun format(pixelFormat: String): FilterNode = FilterNode("format", "pix_fmts" to pixelFormat)

private const val CODES = "codes"
private const val FRAME_CODES = "frameCodes"
private const val GRAIN_CODES = "grainCodes"
private const val GRAIN = "grain"
private const val GRAIN_PLANE = "grainPlane"
private const val WIDE = "wide"
private const val KEPT = "kept"
private const val LUMA_IN = "lumaIn"
private const val LUMA = "luma"
private const val NOISY = "noisy"
private const val RISES_IN = "risesIn"
private const val FALLS_IN = "fallsIn"
private const val RISES = "rises"
private const val FALLS = "falls"
private const val RISEN = "risen"
private const val GLOW = "glow"
private const val GAIN = "gain"
private const val LIT = "lit"
private const val KEPT_CODES = "keptCodes"
private const val OUT = "out"

private const val PHOSPHOR_STEPS = 4096

private const val GRAIN_FORMATS = "yuv420p|yuva420p"
private const val WIDE_RGBA = "gbrap16le"
private const val WIDE_GRAY = "gray16le"
private const val RGB_FORMAT = "gbrap"
private val COLOUR_PLANES = 0 until 3
private const val RGBA_PLANES = 4
private const val RGB = 3
private const val WIDE_FULL = GainMaps.FULL
private const val WIDE_PER_BYTE = 256
private const val WIDE_PER_CODE = WIDE_FULL / 255
