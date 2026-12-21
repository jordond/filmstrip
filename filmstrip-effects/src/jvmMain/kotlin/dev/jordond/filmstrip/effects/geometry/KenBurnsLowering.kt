package dev.jordond.filmstrip.effects.geometry

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.motion.pacedExpression
import java.math.BigDecimal
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal fun kenBurnsFragment(
  spec: KenBurns,
  span: TimeRange,
): FilterFragment {
  val setup = kenBurnsSetup(spec, span)
  val plane = "if(X,0,$setup);0.5+p(ld(1)*W+(X+0.5)*ld(3)-0.5,ld(2)*H+(Y+0.5)*ld(4)-0.5)"
  return FilterFragment(
    chain =
      listOf(
        FilterNode(
          "geq",
          "lum" to plane,
          "cb" to plane,
          "cr" to plane,
          "a" to plane,
        ),
      ),
    readsCompositionClock = true,
  )
}

/**
 * Writes the four edges of the region [spec] shows, as ffmpeg expressions in the order left, top, right, bottom.
 *
 * Each edge reads [clock] as composition time in seconds and lands on the matching edge of [regionAt] for that time.
 *
 * @param spec The pan to write.
 * @param span The clip's slot on the composition's timeline.
 * @param clock The expression that reads composition time in seconds.
 */
@InternalFilmstripApi
public fun kenBurnsEdges(
  spec: KenBurns,
  span: TimeRange,
  clock: String,
): List<String> = edgesOf(spec, kenBurnsEased(spec, span, clock))

internal fun edgesOf(
  spec: KenBurns,
  eased: String,
): List<String> =
  listOf(
    edge(spec.from.left, spec.to.left, eased),
    edge(spec.from.top, spec.to.top, eased),
    edge(spec.from.right, spec.to.right, eased),
    edge(spec.from.bottom, spec.to.bottom, eased),
  )

private fun kenBurnsSetup(
  spec: KenBurns,
  span: TimeRange,
): String {
  val (left, top, right, bottom) = edgesOf(spec, EASED)
  return listOf(
    "st(0,${kenBurnsEased(spec, span, "T")})",
    "st(1,$left)",
    "st(2,$top)",
    "st(3,$right-ld(1))",
    "st(4,$bottom-ld(2))",
  ).joinToString(";")
}

private fun kenBurnsEased(
  spec: KenBurns,
  span: TimeRange,
  clock: String,
): String {
  val length = span.duration?.takeIf { it > Duration.ZERO }
  val progress =
    if (length == null) {
      "0"
    } else {
      "clip(($clock-${number(span.start.toDouble(DurationUnit.SECONDS))})/" +
        "${number(length.toDouble(DurationUnit.SECONDS))},0,1)"
    }
  return spec.easing.pacedExpression(progress)
}

private fun edge(
  from: Float,
  to: Float,
  eased: String,
): String {
  val start = number(from.toDouble())
  return "($start+(${number(to.toDouble())}-$start)*$eased)"
}

private fun number(value: Double): String = BigDecimal(value.toString()).toPlainString()

private const val EASED = "ld(0)"
