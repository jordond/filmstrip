package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.audio.SpeedProvider
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal sealed interface ClipPace : SpeedProvider {
  val clipSpeed: Double
}

internal class ConstantClipSpeed(
  override val clipSpeed: Double,
  decodedUs: Long,
  lengthUs: Long,
) : ClipPace {
  private val speed = speedFor(decodedUs, lengthUs.toDouble())

  override fun getSpeed(timeUs: Long): Float = speed

  override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
}

internal class SlotPace(
  val frames: ShownFrames,
  override val clipSpeed: Double,
) : ClipPace {
  private val starts = frames.inputsUs.toLongArray()
  private val speeds = FloatArray(starts.size)

  init {
    var played = 0.0
    starts.indices.forEach { index ->
      val input = (starts.getOrNull(index + 1) ?: frames.decodedUs) - starts[index]
      val output = frames.outputsUs.getOrNull(index + 1) ?: frames.lengthUs
      speeds[index] = speedFor(input, output - played)
      played += input / speeds[index].toDouble()
    }
  }

  val shown: List<Pair<Duration, Duration>>
    get() = frames.shown.map { (written, position) -> written.microseconds to position.microseconds }

  override fun getSpeed(timeUs: Long): Float = speeds[stretchAt(timeUs)]

  override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = starts.getOrNull(stretchAt(timeUs) + 1) ?: C.TIME_UNSET

  private fun stretchAt(timeUs: Long): Int {
    val found = starts.binarySearch(timeUs)
    return if (found >= 0) found else (-found - 2).coerceAtLeast(0)
  }
}

private fun speedFor(
  input: Long,
  output: Double,
): Float {
  require(input > 0 && output > 0) { "input ($input) and output ($output) must be positive" }
  var speed = (input / output).toFloat()
  while (input / speed.toDouble() < output) speed = Math.nextDown(speed)
  while (input / Math.nextUp(speed).toDouble() >= output) speed = Math.nextUp(speed)
  return speed
}

internal fun speedStepUs(outputUs: Long): Long = ceil(outputUs * FLOAT_STEP / (1 - FLOAT_STEP)).toLong()

private val FLOAT_STEP = Math.ulp(1f).toDouble()
