package dev.jordond.filmstrip.iosharness

import kotlin.concurrent.AtomicLong
import kotlin.concurrent.AtomicReference

data class OverlayPlacement(
  val generation: Long,
  val x: Float,
  val y: Float,
)

class OverlayParams {
  private val current = AtomicReference(OverlayPlacement(0, 0f, 0f))
  private val counter = AtomicLong(0)
  private val writeTimesNs = LongArray(WRITE_HISTORY)

  val placement: OverlayPlacement get() = current.value
  val generation: Long get() = counter.value

  fun setPosition(
    x: Float,
    y: Float,
    atNs: Long,
  ): Long {
    val next = counter.addAndGet(1)
    current.value = OverlayPlacement(next, x, y)
    writeTimesNs[(next % WRITE_HISTORY).toInt()] = atNs
    return next
  }

  fun writeTimeNs(generation: Long): Long = writeTimesNs[(generation % WRITE_HISTORY).toInt()]

  private companion object {
    const val WRITE_HISTORY = 2048
  }
}
