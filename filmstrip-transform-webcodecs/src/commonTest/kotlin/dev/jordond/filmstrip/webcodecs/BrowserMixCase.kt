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

/**
 * What the browser mix suites share: the tones they mix, and the helpers that render a mix in windows and
 * measure what came out.
 */
abstract class BrowserMixCase {
  /**
   * Every window laid end to end, which is what the encoder is handed one call at a time and so is
   * what the assertions have to run against.
   */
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

    // A rate the output does not run at, so the fade is measured through the resampler rather than
    // around it.
    const val SOURCE_RATE = 44_100
    const val CLIP_FRAMES = 120
    val CLIP_DURATION = 4.seconds

    // Room past the last pass, so no pass sits an ulp outside the window and takes the cut path.
    val LOOP_SLACK = 200.milliseconds
    val MIX_DURATION = 3500.milliseconds
    val FLAT = ResolvedGain.constant(1f, Duration.ZERO, CLIP_DURATION)

    // Opus pads both ends of what it encodes, so the analysed span starts and stops inside the
    // tone rather than at the edges of the buffer.
    val ANALYSIS_MARGIN = 200.milliseconds
    val BLOCK = 5.milliseconds
    val WINDOW = 500.milliseconds

    // Four times what a 440Hz tone at this rate can move in one frame, which leaves room for what
    // a lossy round trip adds without leaving room for a click.
    const val MAX_STEP = 0.05f
    const val MIN_BLOCK_RATIO = 0.3f
    const val SILENCE = 0.01f

    // Long enough that a block's energy settles over several cycles of the tone, short enough that
    // the fade barely moves inside one.
    val GAIN_BLOCK = 20.milliseconds

    // A gain node applies its ramp sample by sample, so what is left here is what a block's energy
    // reading costs rather than anything the automation did.
    const val MAX_GAIN_DRIFT = 0.02f
  }
}
