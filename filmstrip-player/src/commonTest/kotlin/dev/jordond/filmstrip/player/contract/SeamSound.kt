package dev.jordond.filmstrip.player.contract

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class HeardSound(
  val samples: FloatArray,
  val sampleRate: Int,
)

class SeamMeasure(
  val quietRun: Duration,
  val phaseStep: Duration,
)

class SeamBound(
  val quietRun: Duration,
  val phaseStep: Duration,
)

val SHARED_SEAM_BOUND = SeamBound(quietRun = 1.seconds * 4 / 48_000, phaseStep = 1.seconds / 48_000)

const val TONE_HZ = 440

val AAC_ACCESS_UNIT: Duration = 1.seconds * 1_024 / 48_000

fun measureSeam(
  heard: HeardSound,
  seamAt: Duration,
): SeamMeasure {
  val rate = heard.sampleRate
  val window = (PHASE_PERIODS * rate.toDouble() / TONE_HZ).roundToInt()
  val near = frameOf(PHASE_CLEARANCE, rate)
  val seam = frameOf(seamAt, rate)
  val before = phaseOver(heard.samples, seam - near - window, window, rate)
  val after = phaseOver(heard.samples, seam + near, window, rate)
  var step = after.phase - before.phase
  while (step > PI) step -= 2 * PI
  while (step <= -PI) step += 2 * PI

  val floor = QUIET_LEVEL * before.amplitude
  var run = 0
  var longest = 0
  for (frame in seam - near until seam + near) {
    run = if (abs(heard.samples[frame]) < floor) run + 1 else 0
    longest = maxOf(longest, run)
  }
  return SeamMeasure(
    quietRun = 1.seconds * longest / rate,
    phaseStep = (step / (2 * PI) / TONE_HZ).seconds,
  )
}

private class TonePhase(
  val phase: Double,
  val amplitude: Float,
)

private fun phaseOver(
  samples: FloatArray,
  from: Int,
  length: Int,
  rate: Int,
): TonePhase {
  var inPhase = 0.0
  var quadrature = 0.0
  for (frame in from until from + length) {
    val angle = 2 * PI * TONE_HZ * frame / rate
    inPhase += samples[frame] * sin(angle)
    quadrature += samples[frame] * cos(angle)
  }
  return TonePhase(
    phase = atan2(quadrature, inPhase),
    amplitude = (2 * sqrt(inPhase * inPhase + quadrature * quadrature) / length).toFloat(),
  )
}

private fun frameOf(
  time: Duration,
  rate: Int,
): Int = (time.inWholeMicroseconds * rate / MICROS_PER_SECOND).toInt()

private const val PHASE_PERIODS = 16
private const val QUIET_LEVEL = 0.05f
private const val MICROS_PER_SECOND = 1_000_000L

private val PHASE_CLEARANCE = 25.milliseconds
