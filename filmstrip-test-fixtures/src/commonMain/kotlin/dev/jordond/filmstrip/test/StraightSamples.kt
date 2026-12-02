package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.media.HdrTransfer
import kotlin.math.abs

public fun straightSampleTolerance(alpha: Int): Float {
  require(alpha in 1..MAX_CODE) { "alpha $alpha is not a visible eight-bit code" }
  return MAX_CODE.toFloat() / alpha
}

public fun straightSignalTolerance(
  alpha: Int,
  straightCode: Int,
  transfer: HdrTransfer,
): Float {
  val straight = sampleOfCode(straightCode)
  val tolerance = straightSampleTolerance(alpha)
  val authored = greySignal(straight.toFloat(), transfer)
  val low = greySignal(maxOf(straight - tolerance, 0f), transfer)
  val high = greySignal(minOf(straight + tolerance, MAX_SAMPLE.toFloat()), transfer)
  return authored.indices.maxOf { maxOf(abs(authored[it] - low[it]), abs(high[it] - authored[it])) }
}

public fun greySignal(
  sample: Float,
  transfer: HdrTransfer,
): FloatArray {
  val level = sample / MAX_SAMPLE
  return transfer.signalFromNits(authoredHdrNits(level, level, level))
}

public fun sampleOfCode(code: Int): Int {
  require(code in 0..MAX_CODE) { "$code is not an eight-bit code" }
  return code * EIGHT_BIT_STEP
}

private const val MAX_CODE = 255
private const val MAX_SAMPLE = 65535
private const val EIGHT_BIT_STEP = 257
