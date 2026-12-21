package dev.jordond.filmstrip.webcodecs.internal.audio

import dev.jordond.filmstrip.transform.internal.SpeedSteps
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

internal class StretchPace(
  private val steps: SpeedSteps,
  private val sourceFrom: Duration,
  private val sampleRate: Int,
) {
  private val factor = steps.constantFactor
  private val outputFrom = steps.outputOffsetAt(sourceFrom)

  val passes: Boolean get() = factor == 1.0

  fun sourceFrameAt(outputFrame: Long): Long {
    if (factor != null) return (outputFrame * factor).roundToLong()
    val reached = steps.sourceOffsetAt(outputFrom + (outputFrame.toDouble() / sampleRate).seconds) - sourceFrom
    return (reached.toDouble(DurationUnit.SECONDS) * sampleRate).roundToLong()
  }
}

internal class TimeStretch(
  private val pace: StretchPace,
  private val channelCount: Int,
  sampleRate: Int,
  private val sourceFrames: Long,
) {
  private val hop = (sampleRate * GRAIN_SECONDS / 2).roundToInt().coerceAtLeast(1)
  private val grain = hop * 2
  private val radius = (sampleRate * SEARCH_SECONDS).roundToInt().coerceAtLeast(1)
  private val stride = (sampleRate / SEARCH_RATE).coerceAtLeast(1)
  private val rise = DoubleArray(hop) { 0.5 - 0.5 * cos(PI * it / hop) }
  private val fall = DoubleArray(hop) { 1.0 - rise[it] }

  private var input = Array(channelCount) { FloatArray(grain * 2) }
  private var mix = FloatArray(grain * 2)
  private var inputBase = 0L
  private var inputEnd = 0L
  private var keepFrom = 0L
  private var finished = false

  private val tail = Array(channelCount) { DoubleArray(hop) }
  private val template = FloatArray(hop)
  private var grainIndex = 0L

  private var ready = Array(channelCount) { FloatArray(hop * 2) }
  private var readyStart = 0
  private var readyEnd = 0

  val skippableFrames: Long get() = max(0L, keepFrom - inputEnd)

  fun push(
    channels: Array<FloatArray>,
    frames: Int,
    offset: Int = 0,
  ) {
    check(!finished) { "A finished stretch takes no more input." }
    val skipped = min(skippableFrames, frames.toLong()).toInt()
    skip(skipped)
    val count = frames - skipped
    if (count == 0) return

    makeRoom(count)
    val at = (inputEnd - inputBase).toInt()
    for (channel in 0 until channelCount) {
      channels[channel].copyInto(input[channel], at, offset + skipped, offset + skipped + count)
    }
    for (index in at until at + count) {
      var sum = 0.0
      for (channel in 0 until channelCount) sum += input[channel][index]
      mix[index] = (sum / channelCount).toFloat()
    }
    inputEnd += count
  }

  fun skip(frames: Int) {
    inputEnd += frames
  }

  fun finish() {
    finished = true
  }

  fun canPull(frames: Int): Boolean {
    while (readyEnd - readyStart < frames) {
      val built = if (pace.passes) passThrough() else nextGrain()
      if (!built) return false
    }
    return true
  }

  fun pull(frames: Int): Array<FloatArray> {
    check(canPull(frames)) { "A stretch needs more input before it can give $frames frames." }
    val out = Array(channelCount) { ready[it].copyOfRange(readyStart, readyStart + frames) }
    readyStart += frames
    return out
  }

  private fun passThrough(): Boolean {
    val end = keepFrom + hop
    if (!finished && inputEnd < end) return false
    val out = claimReady()
    val available = (min(end, inputEnd) - keepFrom).toInt().coerceAtLeast(0)
    val at = (keepFrom - inputBase).toInt()
    for (channel in 0 until channelCount) {
      if (available > 0) input[channel].copyInto(ready[channel], out, at, at + available)
      ready[channel].fill(0f, out + available, out + hop)
    }
    keepFrom = end
    return true
  }

  private fun nextGrain(): Boolean {
    if (grainIndex == 0L) return firstGrain()

    val range = searchRange(grainIndex)
    if (!finished && inputEnd < min(range.last + grain, sourceFrames)) return false

    val start = bestStart(range)
    val out = claimReady()
    val at = (start - inputBase).toInt()
    val available = (inputEnd - start).coerceIn(0L, grain.toLong()).toInt()
    for (channel in 0 until channelCount) {
      val source = input[channel]
      val into = ready[channel]
      val held = tail[channel]
      for (index in 0 until hop) {
        val sample = if (index < available) source[at + index].toDouble() else 0.0
        into[out + index] = (held[index] + sample * rise[index]).toFloat()
      }
      for (index in 0 until hop) {
        val sample = if (hop + index < available) source[at + hop + index].toDouble() else 0.0
        held[index] = sample * fall[index]
      }
    }
    for (index in 0 until hop) {
      template[index] = if (hop + index < available) mix[at + hop + index] else 0f
    }
    grainIndex++
    keepFrom = searchRange(grainIndex).first
    return true
  }

  private fun firstGrain(): Boolean {
    if (!finished && inputEnd < min(hop.toLong(), sourceFrames)) return false

    val available = (inputEnd - inputBase).coerceIn(0L, hop.toLong()).toInt()
    for (channel in 0 until channelCount) {
      for (index in 0 until hop) {
        val sample = if (index < available) input[channel][index].toDouble() else 0.0
        tail[channel][index] = sample * fall[index]
      }
    }
    for (index in 0 until hop) {
      template[index] = if (index < available) mix[index] else 0f
    }
    grainIndex = 1L
    keepFrom = searchRange(grainIndex).first
    return true
  }

  private fun searchRange(index: Long): LongRange {
    val middle = pace.sourceFrameAt(index * hop)
    val centre = max(middle - hop, 0L)
    val latest = max(sourceFrames - grain, 0L)
    val last = min(centre + radius, latest)
    return min(max(centre - radius, 0L), last)..last
  }

  private fun bestStart(range: LongRange): Long {
    val middle = pace.sourceFrameAt(grainIndex * hop)
    var best = (middle - hop).coerceIn(range.first, range.last)
    var bestScore = scoreOf(best)
    var candidate = range.first
    while (candidate <= range.last) {
      val score = scoreOf(candidate)
      if (score > bestScore) {
        best = candidate
        bestScore = score
      }
      candidate++
    }
    return best
  }

  private fun scoreOf(candidate: Long): Double {
    val length = min(hop.toLong(), inputEnd - candidate).toInt()
    if (length <= 0) return 0.0
    val at = (candidate - inputBase).toInt()
    var dot = 0.0
    var energy = 0.0
    var index = 0
    while (index < length) {
      val sample = mix[at + index].toDouble()
      dot += sample * template[index]
      energy += sample * sample
      index += stride
    }
    return if (energy < SILENCE_ENERGY) 0.0 else dot * abs(dot) / energy
  }

  private fun claimReady(): Int {
    val waiting = readyEnd - readyStart
    val capacity = ready[0].size
    if (readyEnd + hop > capacity) {
      val size = if (waiting + hop > capacity) max(capacity * 2, waiting + hop) else capacity
      ready =
        Array(channelCount) { channel ->
          val next = if (size == capacity) ready[channel] else FloatArray(size)
          ready[channel].copyInto(next, 0, readyStart, readyEnd)
          next
        }
      readyStart = 0
      readyEnd = waiting
    }
    val at = readyEnd
    readyEnd += hop
    return at
  }

  private fun makeRoom(count: Int) {
    val from = min(keepFrom, inputEnd)
    val kept = (inputEnd - from).toInt()
    if (kept == 0) inputBase = from
    val shift = (from - inputBase).toInt()
    val needed = kept + count
    val capacity = mix.size
    if (shift + needed <= capacity) return
    val size = if (needed > capacity) max(capacity * 2, needed) else capacity
    input =
      Array(channelCount) { channel ->
        val next = if (size == capacity) input[channel] else FloatArray(size)
        input[channel].copyInto(next, 0, shift, shift + kept)
        next
      }
    val nextMix = if (size == capacity) mix else FloatArray(size)
    mix.copyInto(nextMix, 0, shift, shift + kept)
    mix = nextMix
    inputBase = from
  }

  private companion object {
    const val GRAIN_SECONDS = 0.04

    const val SEARCH_SECONDS = 0.012

    const val SEARCH_RATE = 24_000

    const val SILENCE_ENERGY = 1e-12
  }
}
