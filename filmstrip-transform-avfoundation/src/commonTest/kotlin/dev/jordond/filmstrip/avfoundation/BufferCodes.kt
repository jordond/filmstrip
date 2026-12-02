package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.test.AppleBufferCodes
import kotlin.math.roundToInt

internal fun Triple<Int, Int, Int>.inBufferCodes(): FloatArray =
  AppleBufferCodes.fromDevice(floatArrayOf(first / FULL, second / FULL, third / FULL))

internal fun FloatArray.inProbeCodes(): Triple<Int, Int, Int> {
  val probe = AppleBufferCodes.toDevice(this)
  return Triple((probe[0] * FULL).roundToInt(), (probe[1] * FULL).roundToInt(), (probe[2] * FULL).roundToInt())
}

private const val FULL = 255f

internal fun Triple<Int, Int, Int>.asBufferCodes(): FloatArray = floatArrayOf(first / FULL, second / FULL, third / FULL)
