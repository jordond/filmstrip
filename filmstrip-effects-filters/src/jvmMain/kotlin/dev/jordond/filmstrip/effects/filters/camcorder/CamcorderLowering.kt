package dev.jordond.filmstrip.effects.filters.camcorder

import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effects.RgbRoundTrip
import dev.jordond.filmstrip.geometry.Size
import kotlin.math.ceil
import kotlin.time.Duration

internal fun camcorderResolution(
  camcorder: Camcorder,
  attributes: Attributes,
): EffectResolution {
  val until =
    attributes.span.endExclusive
      ?: return EffectResolution.Unsupported(
        Camcorder.ID,
        "A camcorder display on ffmpeg needs to know where its frames end, and this span runs on with no end.",
      )
  val osd = CamcorderOsd(camcorder, attributes.frameRate)
  return EffectResolution.Resolved(
    PlatformEffect(camcorderFragment(osd, attributes.inputSize, attributes.span.start, until)),
  )
}

internal fun camcorderFragment(
  osd: CamcorderOsd,
  frame: Size,
  from: Duration,
  until: Duration,
): FilterFragment {
  val loops = osdFrameLoops(osd, frame, from, until)
  val sidecar = Sidecar(osdAnimation(osd, frame, from, until), "apng")
  val counts = loops.map { Sidecar(it.animation, "apng") }
  val display =
    if (loops.isEmpty()) {
      listOf(FilterBranch(emptyList(), listOf(movieOf(sidecar)) + toCodes(), listOf(DISPLAY)))
    } else {
      listOf(FilterBranch(emptyList(), listOf(movieOf(sidecar)), listOf(REST))) +
        countBranches(loops, counts, frame, wholeSecondOf(from), until) +
        FilterBranch(listOf(COUNTS, REST), listOf(overlayOf("repeat")) + toCodes(), listOf(DISPLAY))
    }
  return FilterFragment(
    branches =
      display +
        listOf(
          FilterBranch(listOf(FilterBranch.INPUT), RgbRoundTrip.opening(), listOf(PICTURE)),
          FilterBranch(
            listOf(PICTURE, DISPLAY),
            listOf(
              FilterNode("overlay", "format" to "yuv420", "alpha" to "straight", "eof_action" to "repeat"),
            ),
            listOf(LAID),
          ),
        ),
    sidecars = listOf(sidecar) + counts,
    readsCompositionClock = true,
  )
}

private fun countBranches(
  loops: List<OsdFrameLoop>,
  sidecars: List<Sidecar>,
  frame: Size,
  start: Duration,
  until: Duration,
): List<FilterBranch> {
  val only = loops.singleOrNull()
  if (only != null && only.from == start && only.until == until) {
    return listOf(FilterBranch(emptyList(), looped(sidecars[0], only.region, frame, start, until), listOf(COUNTS)))
  }
  val clear =
    FilterBranch(
      emptyList(),
      looped(sidecars[0], loops[0].region, frame, start, until) +
        FilterNode("colorchannelmixer", "rr" to "0", "gg" to "0", "bb" to "0", "aa" to "0"),
      listOf(UNDER),
    )
  val stretches =
    loops.mapIndexed { index, loop ->
      FilterBranch(
        emptyList(),
        looped(sidecars[index], loop.region, frame, loop.from, loop.until),
        listOf("$STRETCH$index"),
      )
    }
  val laid =
    loops.indices.map { index ->
      val under = if (index == 0) UNDER else "$COUNTS$index"
      val out = if (index == loops.lastIndex) COUNTS else "$COUNTS${index + 1}"
      FilterBranch(listOf(under, "$STRETCH$index"), listOf(overlayOf("pass")), listOf(out))
    }
  return listOf(clear) + stretches + laid
}

private fun overlayOf(eofAction: String): FilterNode =
  FilterNode("overlay", "format" to "rgb", "alpha" to "straight", "eof_action" to eofAction)

private fun looped(
  sidecar: Sidecar,
  region: PixelRect,
  frame: Size,
  from: Duration,
  until: Duration,
): List<FilterNode> {
  val first = wholeSecondOf(from).inWholeMicroseconds
  val passes = ceil((until.inWholeMicroseconds - first).toDouble() / MICROS_PER_SECOND).toLong().coerceAtLeast(1)
  return listOf(
    movieOf(sidecar),
    FilterNode("loop", "loop" to "${passes - 1}", "size" to "$LOOP_FRAMES_CEILING", "start" to "0"),
    FilterNode("setpts", "expr" to "PTS+${first / UNIT_MICROS}"),
    FilterNode(
      "trim",
      "start_pts" to "${from.inWholeMicroseconds / UNIT_MICROS}",
      "end_pts" to "${(until.inWholeMicroseconds + UNIT_MICROS - 1) / UNIT_MICROS}",
    ),
    FilterNode(
      "pad",
      "width" to "${frame.width}",
      "height" to "${frame.height}",
      "x" to "${region.left}",
      "y" to "${region.top}",
      "color" to "black@0",
    ),
  )
}

private fun movieOf(sidecar: Sidecar): FilterNode =
  FilterNode("movie", "filename" to sidecar.placeholder, "f" to "apng", "format_opts" to "max_fps=0")

private fun toCodes(): List<FilterNode> =
  listOf(
    FilterNode("format", "pix_fmts" to "rgba"),
    FilterNode(
      "scale",
      "out_color_matrix" to "bt709",
      "out_range" to "tv",
      "flags" to "accurate_rnd+full_chroma_int",
    ),
    FilterNode("format", "pix_fmts" to "yuva420p"),
  )

private const val DISPLAY = "display"
private const val PICTURE = "picture"
private const val LAID = "laid"
private const val REST = "rest"
private const val COUNTS = "counts"
private const val UNDER = "under"
private const val STRETCH = "stretch"

private const val UNIT_MICROS = 10L

private const val LOOP_FRAMES_CEILING = 32_767
