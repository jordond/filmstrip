package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.LiveBranches
import dev.jordond.filmstrip.effect.LiveInput
import dev.jordond.filmstrip.effect.exactCrop
import dev.jordond.filmstrip.effect.fullChromaFormat
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration

internal fun tapePictureFragment(
  look: TapeLook,
  frame: Size,
  opaque: NormalizedRect? = NormalizedRect.Full,
  span: TimeRange = TimeRange(Duration.ZERO),
): FilterFragment {
  val ramp = TapePictureRamp.of(look, span)
  val params = if (ramp == null) TapePictureParams.of(look, span.start) else look.pictureParams(ramp.peak, span.start)
  val figures =
    if (ramp ==
      null
    ) {
      TapePictureFigures.constant(params)
    } else {
      TapePictureFigures(params, look.pictureParams(1.0, span.start), ramp)
    }
  val width = frame.width
  val height = frame.height
  val nodes = TapePictureExpressions(look.seed, params, figures)
  val atStart = ramp?.let { look.pictureParams(it.from, span.start) }
  val atEnd = ramp?.let { look.pictureParams(it.to, span.start) }
  val moving = ramp?.let { TapePictureRampNodes(figures, nodes, width) }
  val startNodes = atStart?.let { TapePictureExpressions(look.seed, it) }
  val endNodes = atEnd?.let { TapePictureExpressions(look.seed, it) }
  val coverage = coverageOf(opaque, width, edgeReach(params, width))
  val normalised =
    listOf(
      FilterNode("scale", "out_range" to "tv"),
      FilterNode("format", "pix_fmts" to if (coverage is Coverage.Opaque) OPAQUE_TAPE_FORMATS else TAPE_FORMAT),
    )
  val margin = tapeMargin(params, width)
  val blurs = { at: TapePictureParams ->
    listOf(gblur(at.lumaSigma * width, LUMA_PLANE), gblur(at.chromaSigma * width / 2.0, CHROMA_PLANES))
  }
  val softened =
    if (moving == null || atStart == null || atEnd == null) {
      blurs(params)
    } else {
      blurs(atStart).map(moving::before) + moving.during(moving.blur()) + blurs(atEnd).map(moving::after)
    }
  val halo = { gain: Double -> FilterNode("lut2", "c0" to "max(0,0.5+x+$gain*(x-y))") }
  val rasterWidth = min(width, RASTER_WIDTH)
  val raster = exactCrop(rasterWidth, height)
  val upscale = FilterNode("scale", "w" to "$width", "h" to "$height", "flags" to "neighbor")
  val unpad = exactCrop(width, height, margin)
  val maskRaster = exactCrop(MASK_WIDTH, height)
  val weightColumns = exactCrop(MASK_WIDTH, height, rasterWidth)
  val paramsAt = { tick: Int -> if (ramp == null) params else look.pictureParams(ramp.levelAt(tick), span.start) }
  val planes =
    TapePicturePlanes(look.seed, figures, paramsAt, rasterWidth, height, nodes.lumaGrainScale, nodes.chromaGrainScale)
  val edges = TapePictureEdgeReads(nodes, params, width)
  val tapeFormat = if (coverage is Coverage.Opaque) OPAQUE_TAPE_FORMATS else TAPE_FORMAT
  val padding = marginNodes(frame, margin, tapeFormat)
  val blurred = { into: String ->
    if (moving == null || atStart == null || atEnd == null) {
      listOf(
        FilterBranch(listOf("sharp"), emptyList(), listOf("near", "far")),
        FilterBranch(listOf("far"), listOf(gblur(HALO_SIGMA * width, LUMA_PLANE)), listOf("wide")),
        FilterBranch(listOf("near", "wide"), listOf(halo(params.haloGain), unpad), listOf(into)),
      )
    } else {
      listOf(
        FilterBranch(listOf("sharp"), emptyList(), listOf("near", "far")),
        FilterBranch(listOf("far"), listOf(moving.outside(gblur(HALO_SIGMA * width, LUMA_PLANE))), listOf("wide")),
        FilterBranch(listOf("wide"), emptyList(), listOf("wideStart", "wideEnd")),
        FilterBranch(listOf("near", "wideStart"), listOf(moving.before(halo(atStart.haloGain))), listOf("ringedStart")),
        FilterBranch(
          listOf("ringedStart", "wideEnd"),
          listOf(moving.after(halo(atEnd.haloGain)), unpad),
          listOf(into),
        ),
      )
    }
  }
  val ringed = { from: String ->
    when (coverage) {
      is Coverage.Opaque -> {
        val tape = padding + nodes.displace(width, margin) + softened
        listOf(FilterBranch(listOf(from), tape, listOf("sharp"))) + blurred("ringed")
      }
      is Coverage.Anywhere -> {
        listOf(FilterBranch(listOf(from), listOf(edges.everywhere()), listOf("ringed")))
      }
      is Coverage.Edges -> {
        val taps = listOf("tapeIn") + edges.reads(coverage, "edgeIn")
        listOf(FilterBranch(listOf(from), emptyList(), taps)) +
          tapeBranches(nodes, frame, margin, "tapeIn", softened) + blurred("ringedBase") +
          edges.branches(coverage, "edgeIn", "ringedBase", "ringed", height)
      }
    }
  }
  val liveInput = { pad: String, planeAt: (Int) -> ByteArray, planeWidth: Int ->
    LiveInput(
      pad = pad,
      width = planeWidth,
      height = height,
      ticksPerSecond = TICK_RATE,
      key = "tape.$pad:$look${ramp?.let { ":${it.startTick}" }.orEmpty()}",
      planeAt = planeAt,
      tickOpening = TapePictureSignal::tickOpening,
      carriesChroma = true,
    )
  }
  val graded = { stopsWithFrame: Boolean ->
    if (moving == null || startNodes == null || endNodes == null) {
      listOf(FilterBranch(listOf("ringed", "grain"), listOf(nodes.grade(stopsWithFrame)), listOf("graded")))
    } else {
      listOf(
        FilterBranch(listOf("grain"), emptyList(), listOf("grainStart", "grainRamp", "grainEnd")),
        FilterBranch(
          listOf("ringed", "grainStart"),
          listOf(moving.before(startNodes.grade(stopsWithFrame))),
          listOf("gradedStart"),
        ),
        FilterBranch(
          listOf("gradedStart", "grainRamp"),
          listOf(moving.during(moving.grade(stopsWithFrame))),
          listOf("gradedRamp"),
        ),
        FilterBranch(
          listOf("gradedRamp", "grainEnd"),
          listOf(moving.after(endNodes.grade(stopsWithFrame))),
          listOf("graded"),
        ),
      )
    }
  }
  val snows = params.trackingSnow > 0.0 || params.snow > 0.0
  val landed = if (snows) "landed" else "out"
  val snowBranches = { stopsWithFrame: Boolean ->
    if (snows) {
      listOf(
        FilterBranch(listOf("landed", "mask"), listOf(nodes.takeSnowWeight(stopsWithFrame)), listOf("unsnowed")),
        FilterBranch(listOf("unsnowed", "snow"), listOf(nodes.addSnow(stopsWithFrame)), listOf("out")),
      )
    } else {
      emptyList()
    }
  }
  val drawnSnow =
    if (snows) {
      listOf(
        FilterBranch(listOf("maskIn"), listOf(maskRaster, nodes.snowMask(), upscale), listOf("mask")),
        FilterBranch(listOf("snowIn"), listOf(raster, nodes.snowMap(), upscale), listOf("snow")),
      )
    } else {
      emptyList()
    }
  val liveSnow =
    if (snows) {
      listOf(
        FilterBranch(listOf(SNOW_PLANE), emptyList(), listOf("snowSide", "maskSide")),
        FilterBranch(listOf("snowSide"), listOf(raster, upscale), listOf("snow")),
        FilterBranch(listOf("maskSide"), listOf(weightColumns, upscale), listOf("mask")),
      )
    } else {
      emptyList()
    }
  val idle = ramp != null && ramp.to == 0.0 && moving != null
  val idled = { branch: FilterBranch ->
    if (idle) FilterBranch(branch.reads, branch.nodes.map { checkNotNull(moving).idle(it) }, branch.writes) else branch
  }
  val held = { planeAt: (Int) -> ByteArray ->
    val end = ramp?.endTick
    val kept by lazy { planeAt(checkNotNull(end)) }
    if (idle) { tick: Int -> if (tick < checkNotNull(end)) planeAt(tick) else kept } else planeAt
  }
  val snowInputs =
    if (snows) {
      listOf(
        liveInput(SNOW_PLANE, held { tick -> planes.snowAt(tick, MASK_WIDTH) }, rasterWidth + MASK_WIDTH),
      )
    } else {
      emptyList()
    }
  return FilterFragment(
    readsCompositionClock = true,
    branches =
      (
        listOf(
          FilterBranch(listOf(FilterBranch.INPUT), normalised, listOf("frame")),
          FilterBranch(
            listOf("frame"),
            emptyList(),
            listOf("tape", "grainIn", "dropIn") + if (snows) listOf("maskIn", "snowIn") else emptyList(),
          ),
        ) + ringed("tape") +
          listOf(
            FilterBranch(listOf("grainIn"), listOf(raster, nodes.grainMap(), upscale), listOf("grain")),
          ) + graded(false) +
          listOf(
            FilterBranch(listOf("dropIn"), listOf(raster, nodes.dropMap(), upscale), listOf("drop")),
            FilterBranch(listOf("graded", "drop"), listOf(nodes.landDropout()), listOf(landed)),
          ) + drawnSnow + snowBranches(false)
      ).map(idled),
    live =
      LiveBranches(
        inputs =
          listOf(
            liveInput(GRAIN_PLANE, held(planes::grainAt), rasterWidth),
            liveInput(DROP_PLANE, held(planes::dropAt), rasterWidth),
          ) + snowInputs,
        branches =
          (
            listOf(FilterBranch(listOf(FilterBranch.INPUT), normalised, listOf("frame"))) + ringed("frame") +
              listOf(
                FilterBranch(listOf(GRAIN_PLANE), listOf(upscale), listOf("grain")),
              ) + graded(true) +
              listOf(
                FilterBranch(listOf(DROP_PLANE), listOf(upscale), listOf("drop")),
                FilterBranch(
                  listOf("graded", "drop"),
                  listOf(nodes.landDropout(stopsWithFrame = true)),
                  listOf(landed),
                ),
              ) + liveSnow + snowBranches(true)
          ).map(idled),
        needsBt709Frames = true,
      ),
  )
}

private fun tapeBranches(
  nodes: TapePictureExpressions,
  frame: Size,
  margin: Int,
  from: String,
  softened: List<FilterNode>,
): List<FilterBranch> {
  val width = frame.width
  val pad = marginNodes(frame, margin, TAPE_FORMAT)
  val alpha = FilterNode("extractplanes", "planes" to "a")
  val half = FilterNode("scale", "w" to "ceil(iw/2)", "h" to "ceil(ih/2)", "flags" to "area")
  val alphaHalved = if (frame.width % 2 == 0 && frame.height % 2 == 0) listOf(half) else listOf(half, SQUARE_PIXELS)
  val alphaFrame = FilterNode("mergeplanes", "mapping" to ALPHA_FRAME_MAPPING, "format" to "yuva420p")
  return listOf(
    FilterBranch(listOf(from), pad, listOf("padded")),
    FilterBranch(listOf("padded"), emptyList(), listOf("colour", "coverage")),
    FilterBranch(listOf("coverage"), listOf(alpha), listOf("alpha")),
    FilterBranch(listOf("alpha"), emptyList(), listOf("alphaLuma", "alphaHalf", "alphaCarry")),
    FilterBranch(listOf("alphaHalf"), alphaHalved, listOf("alphaChroma")),
    FilterBranch(listOf("alphaChroma"), emptyList(), listOf("alphaCb", "alphaCr", "alphaShift")),
    FilterBranch(listOf("alphaLuma", "alphaCb", "alphaCr", "alphaCarry"), listOf(alphaFrame), listOf("weights")),
    FilterBranch(
      listOf("colour", "weights"),
      listOf(nodes.premultiply(), nodes.displace(width, margin)),
      listOf("moved"),
    ),
    FilterBranch(listOf("alphaShift"), listOf(nodes.displaceChromaAlpha(width, margin)), listOf("chromaMoved")),
    FilterBranch(listOf("moved"), emptyList(), listOf("movedColour", "movedCoverage")),
    FilterBranch(listOf("movedCoverage"), listOf(alpha), listOf("movedAlpha")),
    FilterBranch(listOf("movedAlpha"), emptyList(), listOf("movedLuma", "movedCarry")),
    FilterBranch(listOf("chromaMoved"), emptyList(), listOf("movedCb", "movedCr")),
    FilterBranch(listOf("movedLuma", "movedCb", "movedCr", "movedCarry"), listOf(alphaFrame), listOf("movedWeights")),
    FilterBranch(listOf("movedColour", "movedWeights"), listOf(nodes.divide()) + softened, listOf("sharp")),
  )
}

private fun marginNodes(
  frame: Size,
  margin: Int,
  formats: String,
): List<FilterNode> {
  val pad =
    FilterNode(
      "pad",
      "w" to "${frame.width + 2 * margin}",
      "h" to "ih",
      "x" to "$margin",
      "y" to "0",
      "color" to "black",
    )
  if (frame.width % 2 == 0 && frame.height % 2 == 0) return listOf(pad)

  fun sited(format: String) =
    listOf(
      FilterNode(
        "scale",
        "flags" to "neighbor",
        "in_chroma_loc" to CHROMA_SITING,
        "out_chroma_loc" to CHROMA_SITING,
      ),
      FilterNode("format", "pix_fmts" to format),
    )
  return sited(formats.split('|').joinToString("|") { fullChromaFormat(it) }) + pad + sited(formats)
}

private fun tapeMargin(
  params: TapePictureParams,
  width: Int,
): Int {
  val pixels = ceil(MARGIN_SIGMAS * max(params.wideSigma, params.chromaSigma) * width).toInt()
  return max(pixels + pixels % 2, 2)
}

private fun gblur(
  sigma: Double,
  planes: Int,
): FilterNode =
  FilterNode(
    "gblur",
    "sigma" to "${max(sigma, MIN_SIGMA)}",
    "sigmaV" to "0",
    "steps" to "$GBLUR_STEPS",
    "planes" to "$planes",
  )

private const val GBLUR_STEPS = 6
private const val MARGIN_SIGMAS = 4.0
private const val TAPE_FORMAT = "yuva420p"
private const val CHROMA_SITING = "left"
private val SQUARE_PIXELS = FilterNode("setsar", "sar" to "1")
private const val OPAQUE_TAPE_FORMATS = "yuv420p|yuva420p"

private const val ALPHA_FRAME_MAPPING = "0x00102030"
private const val LUMA_PLANE = 1
private const val CHROMA_PLANES = 6

private const val MIN_SIGMA = 0.01
internal const val LUMA_BLACK = 16
internal const val LUMA_WHITE = 235
internal const val LUMA_CODES = 219
internal const val CHROMA_ZERO = 128
internal const val CHROMA_CODES = 224
internal const val MID_SCALE = 128
internal const val GRAIN_REACH = 120.0
internal const val MIN_GRAIN_CODES = 0.01
internal const val FULL_SCALE = 255
private const val RASTER_WIDTH = 640
private const val MASK_WIDTH = 2

private const val GRAIN_PLANE = "grainPlane"
private const val DROP_PLANE = "dropPlane"
private const val SNOW_PLANE = "snowPlane"
