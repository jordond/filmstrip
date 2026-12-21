package dev.jordond.filmstrip.test

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

public object ToneAnalysis {
  public const val MEASURED_GAIN_TOLERANCE: Float = 0.05f

  public fun amplitudeOf(
    samples: FloatArray,
    frequencyHz: Int,
    sampleRate: Int,
  ): Float {
    if (samples.isEmpty()) return 0f
    val k = 2.0 * cos(2.0 * PI * frequencyHz / sampleRate)
    var previous = 0.0
    var beforeThat = 0.0
    for (sample in samples) {
      val current = sample + k * previous - beforeThat
      beforeThat = previous
      previous = current
    }
    val power = previous * previous + beforeThat * beforeThat - k * previous * beforeThat
    return (2.0 * sqrt(max(power, 0.0)) / samples.size).toFloat()
  }

  public fun amplitudeOver(
    samples: FloatArray,
    from: Int,
    length: Int,
    frequencyHz: Int,
    sampleRate: Int,
  ): Float {
    val start = from.coerceIn(0, samples.size)
    val end = (from + length).coerceIn(start, samples.size)
    if (end == start) return 0f
    return amplitudeOf(samples.copyOfRange(start, end), frequencyHz, sampleRate)
  }

  public fun levelOver(
    samples: FloatArray,
    from: Int,
    length: Int,
    frequencyHz: Int,
    sampleRate: Int,
    windowSamples: Int = sampleRate / LEVEL_WINDOWS_PER_SECOND,
  ): Float {
    val windows = length / windowSamples
    if (windows == 0) return 0f
    var total = 0f
    for (window in 0 until windows) {
      total += amplitudeOver(samples, from + window * windowSamples, windowSamples, frequencyHz, sampleRate)
    }
    return total / windows
  }

  public fun rmsOver(
    samples: FloatArray,
    from: Int,
    length: Int,
  ): Float {
    val start = from.coerceIn(0, samples.size)
    val end = (from + length).coerceIn(start, samples.size)
    if (end == start) return 0f
    var squares = 0.0
    for (frame in start until end) squares += samples[frame].toDouble() * samples[frame]
    return sqrt(squares / (end - start)).toFloat()
  }

  private const val LEVEL_WINDOWS_PER_SECOND = 100

  public fun toMono(
    interleaved: FloatArray,
    channels: Int,
  ): FloatArray {
    if (channels <= 1) return interleaved
    val frames = interleaved.size / channels
    return FloatArray(frames) { frame ->
      var total = 0f
      for (channel in 0 until channels) total += interleaved[frame * channels + channel]
      total / channels
    }
  }
}
