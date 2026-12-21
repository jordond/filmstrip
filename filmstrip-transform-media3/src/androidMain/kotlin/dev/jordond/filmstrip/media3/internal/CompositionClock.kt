package dev.jordond.filmstrip.media3.internal

import android.content.Context
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.PassthroughShaderProgram
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.DurationUnit

internal class CompositionClock(
  private val offset: Duration,
  private val speed: SpeedSteps = UNIT_SPEED_STEPS,
  shown: List<Pair<Duration, Duration>> = emptyList(),
) : GlEffect {
  private val writtenUs =
    (shown as? DurationPairs)?.sharedFirstUs() ?: LongArray(shown.size) { shown[it].first.inWholeMicroseconds }
  private val positionsUs =
    (shown as? DurationPairs)?.sharedSecondUs() ?: LongArray(shown.size) { shown[it].second.inWholeMicroseconds }

  val itemClock: GlEffect = GlEffect { _, _ -> RestampShaderProgram(::itemTimeUsOf) }

  fun compositionTimeOf(itemTime: Duration): Duration {
    if (positionsUs.isEmpty()) return offset + speed.outputOffsetAt(itemTime)
    val itemUs = itemTime.inWholeMicroseconds
    return offset +
      mapped(itemUs, from = positionsUs, to = writtenUs) { outputLengthOf(it, edgeFactorOf(it)) }.microseconds
  }

  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = RestampShaderProgram { compositionTimeOf(it.microseconds).inWholeMicroseconds }

  fun itemTimeUsOf(compositionTimeUs: Long): Long {
    val intoClip = compositionTimeUs - offset.inWholeMicroseconds
    if (positionsUs.isEmpty()) {
      return speed.sourceOffsetAt(intoClip.microseconds).toDouble(DurationUnit.MICROSECONDS).roundToLong()
    }
    return mapped(intoClip, from = writtenUs, to = positionsUs) { sourceLengthOf(it, edgeFactorOf(it)) }
  }

  private fun edgeFactorOf(past: Duration): Double =
    if (past.isNegative()) speed.steps.first().factor else speed.steps.last().factor
}

private fun mapped(
  valueUs: Long,
  from: LongArray,
  to: LongArray,
  beyond: (Duration) -> Duration,
): Long {
  val found = from.binarySearch(valueUs)
  val index = if (found >= 0) found else (-found - 2).coerceAtLeast(0)
  val past = valueUs - from[index]
  if (past == 0L) return to[index]
  if (index == from.lastIndex || past < 0) {
    return to[index] + beyond(past.microseconds).toDouble(DurationUnit.MICROSECONDS).roundToLong()
  }
  val share = past.toDouble() / (from[index + 1] - from[index])
  return to[index] + (share * (to[index + 1] - to[index])).roundToLong()
}

private class RestampShaderProgram(
  private val restamp: (Long) -> Long,
) : PassthroughShaderProgram() {
  override fun queueInputFrame(
    glObjectsProvider: GlObjectsProvider,
    inputTexture: GlTextureInfo,
    presentationTimeUs: Long,
  ) {
    super.queueInputFrame(glObjectsProvider, inputTexture, restamp(presentationTimeUs))
  }
}
