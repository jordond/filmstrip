package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.motion.pacedExpression

internal class TapePictureFigures(
  val params: TapePictureParams,
  val unit: TapePictureParams,
  val ramp: TapePictureRamp?,
) {
  val moves: Boolean get() = ramp != null

  val noise: TapePictureParams get() = if (moves) unit else params

  fun linear(
    level: String,
    read: TapePictureParams.() -> Double,
  ): String = if (moves) "(${unit.read()}*$level)" else params.read().toString()

  fun squared(
    level: String,
    read: TapePictureParams.() -> Double,
  ): String = if (moves) "(${unit.read()}*($level*$level))" else params.read().toString()

  fun snowWeight(
    level: String,
    band: String,
  ): String {
    val inBand = "${linear(level) { trackingSnow }}*$band"
    return if (noise.snow > 0.0) "max($inBand,${linear(level) { snow }})" else inBand
  }

  fun chromaLoss(level: String): String =
    if (moves) {
      "(${unit.trackingChromaLoss}*min(1,$level/${checkNotNull(ramp).colourReference}))"
    } else {
      params.trackingChromaLoss.toString()
    }

  fun levelAt(tick: String): String {
    val ramp = checkNotNull(ramp) { "A look that holds one strength has no level to write." }
    val progress = "clip(($tick-${ramp.startTick})/${ramp.overTicks},0,1)"
    val eased = ramp.easing.pacedExpression(progress)
    return "(${ramp.from}*(1-$eased)+${ramp.to}*$eased)"
  }

  fun before(tick: String): String = "lte($tick,${checkNotNull(ramp).startTick})"

  fun during(tick: String): String = checkNotNull(ramp).let { "gt($tick,${it.startTick})*lt($tick,${it.endTick})" }

  fun after(tick: String): String = "gte($tick,${checkNotNull(ramp).endTick})"

  companion object {
    fun constant(params: TapePictureParams): TapePictureFigures = TapePictureFigures(params, params, null)
  }
}

internal fun tickExpression(time: String): String =
  "floor((floor($time*$TICK_CLOCK_BASE+$TICK_CLOCK_ROUNDING)+$TICK_CLOCK_ROUNDING)/$TICK_CLOCK_BASE*$TICK_RATE+" +
    "$TICK_ROUNDING+$TICK_MARGIN)"
