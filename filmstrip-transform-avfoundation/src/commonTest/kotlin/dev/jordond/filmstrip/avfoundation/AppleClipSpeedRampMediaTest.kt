package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(ExperimentalForeignApi::class)
class AppleClipSpeedRampMediaTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a ramped clip shows and plays the source its speed steps reach`() =
    runTest(timeout = TIMEOUT) {
      val picture = TestScratch.directory + "filmstrip-apple-ramp-picture.mov"
      val sweep = TestScratch.directory + "filmstrip-apple-ramp-sweep.caf"
      withContext(Dispatchers.Default) {
        writeOffGridClip(picture, FrameRate.of(RAMP_SOURCE_RATE), FRAMES, RAMP_SOURCE)
        writePcmClip(sweep, RAMP_SOURCE) { SWEEP_FROM_HZ * it + SWEEP_HZ_PER_SECOND / 2 * it * it }
      }
      val steps = speedStepsOf(RAMP, RAMP_FROM, RAMP_TO, FrameRate.of(RATE))
      val output = TestScratch.directory + "filmstrip-apple-ramp.mp4"

      filmstrip.exportOrFail(ramped(picture, sweep), ExportSpec(frameRate = FrameRate.of(RATE)), output)

      val audio = audioOf(output)
      val written = audio.samples.size.toDouble() / audio.sampleRate
      withClue("the ramp wrote $written s of audio, expected ${steps.outputLength}") {
        (abs(written - steps.outputLength.toDouble(DurationUnit.SECONDS)) <= AUDIO_LENGTH_TOLERANCE_SECONDS)
          .shouldBeTrue()
      }
      val grid = (0 until FRAMES).map { 1.seconds * it / RAMP_SOURCE_RATE }
      steps.steps.forEachIndexed { index, step ->
        val slot = outputSlotOf((step.outputFrom + step.outputTo) / 2, FrameRate.of(RATE))
        val target = sourceTimeOfSlot(RAMP_FROM, Duration.ZERO, steps, slot, FrameRate.of(RATE), RAMP_FROM)
        val shown = frameIndexOf(frameOf(output, outputSlotTime(slot, FrameRate.of(RATE))))
        withClue("slot $slot in step $index showed source frame $shown, the shared offset reaches $target") {
          shown shouldBe nearestSourceFrame(grid, target)
        }
      }
      steps.steps.drop(1).dropLast(1).forEachIndexed { index, step ->
        val middle = (step.outputFrom + step.outputTo) / 2
        val heard = audio.sweepTimeAt(middle)
        val reached = (RAMP_FROM + steps.sourceOffsetAt(middle)).toDouble(DurationUnit.SECONDS)
        withClue("step ${index + 1} at factor ${step.factor} played source $heard s where the steps reach $reached s") {
          (abs(reached - heard) <= TIME_PITCH_ALIGNMENT_SECONDS).shouldBeTrue()
        }
      }

      remove(output, picture, sweep)
    }

  @Test
  fun `a ramp through a steady tone exports no click at its joins`() =
    runTest(timeout = TIMEOUT) {
      val picture = TestScratch.directory + "filmstrip-apple-ramp-join-picture.mov"
      val tone = TestScratch.directory + "filmstrip-apple-ramp-tone.caf"
      withContext(Dispatchers.Default) {
        writeOffGridClip(picture, FrameRate.of(RAMP_SOURCE_RATE), FRAMES, RAMP_SOURCE)
        writePcmClip(tone, RAMP_SOURCE) { PRIMARY_HZ * it }
      }
      val steps = speedStepsOf(RAMP, RAMP_FROM, RAMP_TO, FrameRate.of(RATE))
      val output = TestScratch.directory + "filmstrip-apple-ramp-join.mp4"

      filmstrip.exportOrFail(ramped(picture, tone), ExportSpec(frameRate = FrameRate.of(RATE)), output)

      val audio = audioOf(output)
      val ownStep = 2 * PI * PRIMARY_HZ / audio.sampleRate
      steps.steps.drop(1).forEach { step ->
        val window = audio.around(step.outputFrom, JOIN_WINDOW)
        val peak = window.maxOf { abs(it) }
        val jump = window.toList().zipWithNext { a, b -> abs(b - a) }.max()
        withClue("the join at ${step.outputFrom} jumped $jump against a peak of $peak") {
          (jump <= peak * ownStep * JOIN_STEP_ALLOWANCE).shouldBeTrue()
        }
      }

      remove(output, picture, tone)
    }

  private fun ramped(
    picture: String,
    sound: String,
  ): Composition =
    compositionOf {
      track(TrackContent.Video) {
        clip(MediaSource.ofPath(picture)) {
          trim(TimeRange.of(RAMP_FROM, RAMP_TO))
          speed(RAMP)
        }
      }
      track(TrackContent.Audio) {
        clip(MediaSource.ofPath(sound)) {
          trim(TimeRange.of(RAMP_FROM, RAMP_TO))
          speed(RAMP)
        }
      }
    }

  private fun AudioProbe.around(
    at: Duration,
    half: Duration,
  ): FloatArray {
    val from = ((at - half).toDouble(DurationUnit.SECONDS) * sampleRate).toInt().coerceAtLeast(1)
    val to = ((at + half).toDouble(DurationUnit.SECONDS) * sampleRate).toInt().coerceAtMost(samples.size)
    return samples.copyOfRange(from, to)
  }

  private fun AudioProbe.sweepTimeAt(at: Duration): Double {
    val middle = at.toDouble(DurationUnit.SECONDS) * sampleRate
    val crossings =
      (
        (middle - SWEEP_WINDOW_SAMPLES).toInt().coerceAtLeast(1) until
          (middle + SWEEP_WINDOW_SAMPLES).toInt().coerceAtMost(samples.size)
      ).filter { samples[it - 1] < 0f && samples[it] >= 0f }
        .map { (it - 1 + -samples[it - 1] / (samples[it] - samples[it - 1])) / sampleRate }
    val periods = crossings.zipWithNext { a, b -> b - a }.sorted()
    val hz = 1 / periods[periods.size / 2]
    return (hz - SWEEP_FROM_HZ) / SWEEP_HZ_PER_SECOND
  }

  private fun remove(vararg paths: String) {
    paths.forEach { NSFileManager.defaultManager.removeItemAtPath(it, error = null) }
  }

  private companion object {
    val TIMEOUT = 3.minutes
    const val RATE = 30
    const val FRAMES = 27
    const val PRIMARY_HZ = 440
    const val AUDIO_LENGTH_TOLERANCE_SECONDS = 2.0 * 1024 / 48_000
    const val RAMP_SOURCE_RATE = 10
    val RAMP_SOURCE = 2_700.milliseconds
    val RAMP_FROM = 200.milliseconds
    val RAMP_TO = 2_500.milliseconds
    val RAMP =
      ClipSpeed.Ramp(
        listOf(SpeedPoint(RAMP_FROM, 1.0), SpeedPoint(1_350.milliseconds, 0.25), SpeedPoint(RAMP_TO, 1.0)),
      )
    const val SWEEP_FROM_HZ = 300.0
    const val SWEEP_HZ_PER_SECOND = 200.0
    const val SWEEP_WINDOW_SAMPLES = 720
    const val TIME_PITCH_ALIGNMENT_SECONDS = 1024.0 / 48_000
    val JOIN_WINDOW = 10.milliseconds
    const val JOIN_STEP_ALLOWANCE = 1.5
  }
}
