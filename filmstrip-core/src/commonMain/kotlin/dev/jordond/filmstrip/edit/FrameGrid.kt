package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.FrameRate
import kotlin.math.absoluteValue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

/**
 * The output slot [time] lands on at [frameRate].
 *
 * Slots run from zero at the start of the composition, one every `1 / frameRate` seconds. A time between two slots
 * takes the nearer one, and a time exactly half way takes the later one. Exact whole microsecond arithmetic, so a time
 * on a whole second lands on that second's own slot at a whole rate, and 1001 seconds lands on slot 30000 at
 * 30000/1001. A time before the composition lands on its first slot, and one too far out to count in microseconds, an
 * infinite one included, lands on the last slot that can be counted.
 */
@InternalFilmstripApi
public fun outputSlotOf(
  time: Duration,
  frameRate: FrameRate,
): Long {
  val micros = time.inWholeMicroseconds.coerceAtLeast(0)
  val perDenominator = frameRate.denominator * MICROS_PER_SECOND
  return mulAddDiv(micros, frameRate.numerator.toLong(), perDenominator / 2, perDenominator)
}

/**
 * The output slot [time] lands on at a whole [frameRate].
 *
 * @throws IllegalArgumentException when [frameRate] is zero or negative.
 */
@InternalFilmstripApi
public fun outputSlotOf(
  time: Duration,
  frameRate: Int,
): Long = outputSlotOf(time, FrameRate.of(frameRate))

/**
 * The output slots [span] covers at [frameRate].
 *
 * Runs from the slot the span's start lands on up to, and not including, the slot its end lands on, so the span covers
 * one slot for each point half way between two slots that it reaches. Two spans laid end to end cover ranges that
 * meet, and a span that reaches no half way point covers none. The span must carry an end.
 */
@InternalFilmstripApi
public fun outputSlotsOf(
  span: TimeRange,
  frameRate: FrameRate,
): LongRange = outputSlotOf(span.start, frameRate) until outputSlotOf(checkNotNull(span.endExclusive), frameRate)

/**
 * The output slots [span] covers at a whole [frameRate].
 *
 * @throws IllegalArgumentException when [frameRate] is zero or negative.
 */
@InternalFilmstripApi
public fun outputSlotsOf(
  span: TimeRange,
  frameRate: Int,
): LongRange = outputSlotsOf(span, FrameRate.of(frameRate))

/**
 * Where [slot] sits on the composition timeline at [frameRate].
 *
 * Whole microseconds, rounded toward zero, so a slot's time never lands later than a frame written on it. A slot too
 * far out to count in microseconds reads the last microsecond that can be counted.
 */
@InternalFilmstripApi
public fun outputSlotTime(
  slot: Long,
  frameRate: FrameRate,
): Duration {
  val magnitude = slot.coerceAtLeast(-Long.MAX_VALUE).absoluteValue
  val micros = mulAddDiv(magnitude, frameRate.denominator * MICROS_PER_SECOND, 0, frameRate.numerator.toLong())
  return (if (slot < 0) -micros else micros).microseconds
}

/**
 * Where [slot] sits on the composition timeline at a whole [frameRate].
 *
 * @throws IllegalArgumentException when [frameRate] is zero or negative.
 */
@InternalFilmstripApi
public fun outputSlotTime(
  slot: Long,
  frameRate: Int,
): Duration = outputSlotTime(slot, FrameRate.of(frameRate))

// floor((a * b + add) / divisor) for a, b and add at or above zero and a positive divisor. The product can pass a Long
// at a rate read off a fine time scale, so it is carried in two halves and divided bit by bit, saturating at
// Long.MAX_VALUE.
private fun mulAddDiv(
  a: Long,
  b: Long,
  add: Long,
  divisor: Long,
): Long {
  if (a == 0L || b <= (Long.MAX_VALUE - add) / a) return (a * b + add) / divisor
  val (productHigh, productLow) = multiplyWide(a.toULong(), b.toULong())
  val low = productLow + add.toULong()
  val high = productHigh + if (low < productLow) 1uL else 0uL
  val by = divisor.toULong()
  if (high >= by) return Long.MAX_VALUE
  var remainder = high
  var quotient = 0uL
  for (bit in 63 downTo 0) {
    remainder = (remainder shl 1) or ((low shr bit) and 1uL)
    quotient = quotient shl 1
    if (remainder >= by) {
      remainder -= by
      quotient = quotient or 1uL
    }
  }
  return if (quotient > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else quotient.toLong()
}

private fun multiplyWide(
  a: ULong,
  b: ULong,
): Pair<ULong, ULong> {
  val a0 = a and LOW_HALF
  val a1 = a shr HALF_BITS
  val b0 = b and LOW_HALF
  val b1 = b shr HALF_BITS
  val p00 = a0 * b0
  val p01 = a0 * b1
  val p10 = a1 * b0
  val middle = (p00 shr HALF_BITS) + (p01 and LOW_HALF) + (p10 and LOW_HALF)
  val low = (p00 and LOW_HALF) or (middle shl HALF_BITS)
  val high = a1 * b1 + (p01 shr HALF_BITS) + (p10 shr HALF_BITS) + (middle shr HALF_BITS)
  return high to low
}

private const val MICROS_PER_SECOND = 1_000_000L
private const val HALF_BITS = 32
private const val LOW_HALF = 0xFFFF_FFFFuL
