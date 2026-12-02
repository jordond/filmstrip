@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.Float32Array
import dev.jordond.filmstrip.webcodecs.internal.interop.OfflineAudioContext
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

abstract class BrowserMixCase {
  internal fun joined(windows: List<AudioBuffer>): Float32Array {
    val total = windows.sumOf { it.length }
    val joined = OfflineAudioContext(1, total, OUTPUT_RATE.toFloat()).createBuffer(1, total, OUTPUT_RATE.toFloat())
    var at = 0
    windows.forEach { window ->
      val samples = Float32Array(window.length)
      window.copyFromChannel(samples, 0, 0)
      joined.copyToChannel(samples, 0, at)
      at += window.length
    }
    return joined.getChannelData(0)
  }

  internal fun rms(
    samples: Float32Array,
    from: Int,
    size: Int,
  ): Float {
    var sum = 0.0
    for (index in from until from + size) {
      val value = samples.at(index).toDouble()
      sum += value * value
    }
    return sqrt(sum / size).toFloat()
  }

  internal fun framesOf(duration: Duration): Int = (duration.toDouble(DurationUnit.SECONDS) * OUTPUT_RATE).roundToInt()

  internal companion object {
    const val OUTPUT_RATE = 48_000

    const val SOURCE_RATE = 44_100
    const val CLIP_FRAMES = 120
    val CLIP_DURATION = 4.seconds

    val LOOP_SLACK = 200.milliseconds
    val MIX_DURATION = 3500.milliseconds
    val FLAT = ResolvedGain.constant(1f, Duration.ZERO, CLIP_DURATION)

    val ANALYSIS_MARGIN = 200.milliseconds
    val BLOCK = 5.milliseconds
    val WINDOW = 500.milliseconds

    const val MAX_STEP = 0.05f
    const val MIN_BLOCK_RATIO = 0.3f
    const val SILENCE = 0.01f

    val GAIN_BLOCK = 20.milliseconds

    const val MAX_GAIN_DRIFT = 0.02f
  }
}
