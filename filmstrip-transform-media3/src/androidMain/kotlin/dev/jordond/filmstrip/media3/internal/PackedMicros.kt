package dev.jordond.filmstrip.media3.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class MicrosList(
  val array: LongArray,
) : AbstractList<Long>(),
  RandomAccess {
  override val size: Int get() = array.size

  override fun get(index: Int): Long = array[index]
}

internal class DurationList(
  private val micros: LongArray,
  private val shift: Duration = Duration.ZERO,
) : AbstractList<Duration>(),
  RandomAccess {
  override val size: Int get() = micros.size

  override fun get(index: Int): Duration = shift + micros[index].microseconds
}

internal class MicrosPairs(
  val firstUs: LongArray,
  val secondUs: LongArray,
) : AbstractList<Pair<Long, Long>>(),
  RandomAccess {
  init {
    require(firstUs.size == secondUs.size) { "both halves must hold as many values" }
  }

  override val size: Int get() = firstUs.size

  override fun get(index: Int): Pair<Long, Long> = firstUs[index] to secondUs[index]
}

internal class DurationPairs(
  val firstUs: LongArray,
  val secondUs: LongArray,
) : AbstractList<Pair<Duration, Duration>>(),
  RandomAccess {
  init {
    require(firstUs.size == secondUs.size) { "both halves must hold as many values" }
  }

  override val size: Int get() = firstUs.size

  override fun get(index: Int): Pair<Duration, Duration> = firstUs[index].microseconds to secondUs[index].microseconds
}

internal class LongArrayBuilder {
  private var values = LongArray(INITIAL_CAPACITY)

  var size: Int = 0
    private set

  fun add(value: Long) {
    if (size == values.size) values = values.copyOf(size * 2)
    values[size++] = value
  }

  operator fun get(index: Int): Long {
    if (index !in 0..<size) throw IndexOutOfBoundsException("index $index out of $size")
    return values[index]
  }

  fun last(): Long = get(size - 1)

  fun setLast(value: Long) {
    if (size == 0) throw NoSuchElementException("nothing to replace")
    values[size - 1] = value
  }

  fun build(): LongArray = values.copyOf(size)
}

internal fun List<Long>.packed(): LongArray = if (this is MicrosList) array else toLongArray()

private const val INITIAL_CAPACITY = 16
