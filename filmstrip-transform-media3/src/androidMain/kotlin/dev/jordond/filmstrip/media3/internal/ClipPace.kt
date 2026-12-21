package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.audio.SpeedProvider
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import kotlin.math.ceil
import kotlin.time.Duration

internal sealed class ClipPace(
  val steps: SpeedSteps,
  inputsUs: List<Long>,
  outputsUs: List<Long>,
  decodedUs: Long,
  lengthUs: Long,
) : SpeedProvider {
  private val starts: LongArray
  private val speeds: FloatArray

  init {
    val laid = inputsUs.packed()
    val each = FloatArray(laid.size)
    var played = 0.0
    laid.indices.forEach { index ->
      val input = (laid.getOrNull(index + 1) ?: decodedUs) - laid[index]
      val output = outputsUs.getOrNull(index + 1) ?: lengthUs
      each[index] = speedFor(input, output - played)
      played += input / each[index].toDouble()
    }
    val changes = each.changes()
    starts = if (changes.size == laid.size) laid else LongArray(changes.size) { laid[changes[it]] }
    speeds = if (changes.size == each.size) each else FloatArray(changes.size) { each[changes[it]] }
  }

  override fun getSpeed(timeUs: Long): Float = speeds[stretchAt(timeUs)]

  override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = starts.getOrNull(stretchAt(timeUs) + 1) ?: C.TIME_UNSET

  private fun stretchAt(timeUs: Long): Int {
    val found = starts.binarySearch(timeUs)
    return if (found >= 0) found else (-found - 2).coerceAtLeast(0)
  }
}

internal class StepPace private constructor(
  steps: SpeedSteps,
  laid: List<Pair<Long, Long>>,
  decodedUs: Long,
  lengthUs: Long,
) : ClipPace(steps, laid.map { it.first }, laid.map { it.second }, decodedUs, lengthUs) {
  constructor(steps: SpeedSteps, decodedUs: Long, lengthUs: Long) : this(
    steps,
    steps.steps
      .map { it.sourceFrom.inWholeMicroseconds to it.outputFrom.inWholeMicroseconds }
      .filterIndexed { index, (input, output) -> index == 0 || (input < decodedUs && output < lengthUs) },
    decodedUs,
    lengthUs,
  )
}

internal class SlotPace(
  val frames: ShownFrames,
  steps: SpeedSteps,
) : ClipPace(steps, frames.inputsUs, frames.outputsUs, frames.decodedUs, frames.lengthUs) {
  val shown: List<Pair<Duration, Duration>> by lazy {
    DurationPairs(frames.writtenUs.packed(), frames.positionsUs.packed())
  }
}

private fun FloatArray.changes(): IntArray {
  fun changesAt(index: Int) = index == 0 || this[index] != this[index - 1]
  val changes = IntArray(indices.count(::changesAt))
  var at = 0
  indices.forEach { if (changesAt(it)) changes[at++] = it }
  return changes
}

internal val UNIT_SPEED_STEPS: SpeedSteps = steadySpeedSteps(1.0, Duration.ZERO)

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
