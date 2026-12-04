package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.AUDIO_SAMPLE_RATE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.FIRST_BLUE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.PRIMARY_HZ
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.assertOnTheGrid
import dev.jordond.filmstrip.ffmpeg.support.decodedAudio
import dev.jordond.filmstrip.ffmpeg.support.indexedClip
import dev.jordond.filmstrip.ffmpeg.support.toneAt
import dev.jordond.filmstrip.ffmpeg.support.writtenFrames
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class FfmpegClipSpeedMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `a clip at a speed in the middle of the range holds its length and its pitch`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      assertSpeed(0.7, sourceLength = 2.seconds)
      assertSpeed(1.5, sourceLength = 3.seconds)
    }

  @Test
  fun `a clip at the slow end of the range holds its length and its pitch`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      assertSpeed(CLIP_SPEED_RANGE.start, sourceLength = 500.milliseconds)
    }

  @Test
  fun `a clip at the fast end of the range holds its length and its pitch`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      assertSpeed(CLIP_SPEED_RANGE.endInclusive, sourceLength = 16.seconds)
    }

  @Test
  fun `each output slot shows the source frame the shared offset reaches`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      listOf(0.7, 1.5).forEach { speed ->
        val source = indexedClip(FrameRate.of(RATE), 3.seconds, FIRST_BLUE)
        val output = File.createTempFile("filmstrip-speed-frames", ".mp4").also { it.delete() }
        val trimStart = 1.seconds
        val trimmed = 1.seconds
        val composition =
          compositionOf {
            clip(MediaSource.ofPath(source.absolutePath)) {
              trim(TimeRange.of(trimStart, trimStart + trimmed))
              speed(speed)
            }
          }
        fixture.exported(fixture.plannedRun(composition, ExportSpec(frameRate = FrameRate.of(RATE))), output)

        val frames = writtenFrames(output.absolutePath)
        val slot = frames.size / 2
        val shown = frames[slot].shown.shouldNotBeNull().index
        val reached = trimStart + sourceLengthOf(outputSlotTime(slot.toLong(), FrameRate.of(RATE)), speed)
        val expected = reached.toDouble(DurationUnit.SECONDS) * RATE
        withClue("slot $slot at speed $speed showed source frame $shown, expected near $expected") {
          (abs(shown - expected) <= 1.5).shouldBeTrue()
        }

        source.delete()
        output.delete()
      }
    }

  @Test
  fun `a ramped clip shows and plays the source its speed steps reach`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val rate = FrameRate.of(RATE)
      val source = indexedClip(rate, 3.seconds, FIRST_BLUE, sound = 3.seconds, soundExpression = SWEEP)
      val output = File.createTempFile("filmstrip-speed-ramp", ".mp4").also { it.delete() }
      val trimStart = 500.milliseconds
      val trimEnd = 2500.milliseconds
      val ramp =
        ClipSpeed.Ramp(
          listOf(SpeedPoint(trimStart, 1.0), SpeedPoint(1500.milliseconds, 0.25), SpeedPoint(trimEnd, 1.0)),
        )
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(source.absolutePath)) {
            trim(TimeRange.of(trimStart, trimEnd))
            speed(ramp)
          }
        }
      val steps = speedStepsOf(ramp, trimStart, trimEnd, rate)
      composition.duration shouldBe steps.outputLength

      fixture.exported(fixture.plannedRun(composition, ExportSpec(frameRate = rate)), output)

      val frames = writtenFrames(output.absolutePath)
      val grid = (0 until RATE * 3).map { (it * 1_000_000L / RATE).microseconds }
      val samples = decodedAudio(output.absolutePath)
      val written = samples.size.toDouble() / AUDIO_SAMPLE_RATE
      withClue("the ramp wrote $written s of audio, expected ${steps.outputLength}") {
        (abs(written - steps.outputLength.toDouble(DurationUnit.SECONDS)) <= AUDIO_LENGTH_TOLERANCE_SECONDS)
          .shouldBeTrue()
      }
      steps.steps.indices.forEach { index ->
        val step = steps.steps[index]
        val middle = (step.outputFrom + step.outputTo) / 2
        val slot = outputSlotOf(middle, rate)
        val target = sourceTimeOfSlot(trimStart, Duration.ZERO, steps, slot, rate, trimStart)
        val shown = frames[slot.toInt()].shown.shouldNotBeNull().index
        withClue("slot $slot in step $index showed source frame $shown, the shared offset reaches $target") {
          shown shouldBe nearestSourceFrame(grid, target)
        }
      }
      steps.steps.drop(1).dropLast(1).forEachIndexed { index, step ->
        val middle = (step.outputFrom + step.outputTo) / 2
        val heard = samples.sweepTimeAt(middle)
        val reached = (trimStart + steps.sourceOffsetAt(middle)).toDouble(DurationUnit.SECONDS)
        withClue("step ${index + 1} at factor ${step.factor} played source $heard s where the steps reach $reached s") {
          (abs(reached - heard) <= ATEMPO_ALIGNMENT_SECONDS).shouldBeTrue()
        }
      }

      source.delete()
      output.delete()
    }

  private fun FloatArray.sweepTimeAt(at: Duration): Double {
    val middle = at.toDouble(DurationUnit.SECONDS) * AUDIO_SAMPLE_RATE
    val crossings =
      ((middle - SWEEP_WINDOW_SAMPLES).toInt() until (middle + SWEEP_WINDOW_SAMPLES).toInt())
        .filter { this[it - 1] < 0f && this[it] >= 0f }
        .map { (it - 1 + -this[it - 1] / (this[it] - this[it - 1])) / AUDIO_SAMPLE_RATE }
    val hz = (crossings.size - 1) / (crossings.last() - crossings.first())
    return (hz - SWEEP_FROM_HZ) / SWEEP_HZ_PER_SECOND
  }

  private suspend fun assertSpeed(
    speed: Double,
    sourceLength: Duration,
  ) {
    val source = indexedClip(FrameRate.of(RATE), sourceLength, FIRST_BLUE, sound = sourceLength)
    val output = File.createTempFile("filmstrip-speed", ".mp4").also { it.delete() }
    val composition =
      compositionOf {
        clip(MediaSource.ofPath(source.absolutePath)) {
          trim(TimeRange.of(Duration.ZERO, sourceLength))
          speed(speed)
        }
      }
    val length = outputLengthOf(sourceLength, speed)
    composition.duration shouldBe length

    fixture.exported(fixture.plannedRun(composition, ExportSpec(frameRate = FrameRate.of(RATE))), output)

    assertOnTheGrid(
      writtenFrames(output.absolutePath),
      outputSlotOf(length, FrameRate.of(RATE)),
      FrameRate.of(RATE),
      "a clip of $sourceLength at speed $speed",
    )
    val samples = decodedAudio(output.absolutePath)
    val written = samples.size.toDouble() / AUDIO_SAMPLE_RATE
    val expected = length.toDouble(DurationUnit.SECONDS)
    withClue("speed $speed wrote $written s of audio, expected $expected s") {
      (abs(written - expected) <= AUDIO_LENGTH_TOLERANCE_SECONDS).shouldBeTrue()
    }

    val middle = length / 2
    val tone = samples.toneAt(middle, PRIMARY_HZ)
    val shifted = samples.toneAt(middle, shiftedHz(speed))
    withClue("speed $speed read $tone at $PRIMARY_HZ Hz and $shifted at the shifted pitch") {
      (tone > MIN_TONE).shouldBeTrue()
      (shifted < tone / 2).shouldBeTrue()
    }

    source.delete()
    output.delete()
  }

  private fun shiftedHz(speed: Double): Int = (PRIMARY_HZ * speed).toInt().coerceIn(MIN_SHIFTED_HZ, MAX_SHIFTED_HZ)

  private companion object {
    const val RATE = 30

    const val AUDIO_LENGTH_TOLERANCE_SECONDS = 2.0 * 1024 / AUDIO_SAMPLE_RATE

    const val ATEMPO_ALIGNMENT_SECONDS = 1024.0 / AUDIO_SAMPLE_RATE

    const val SWEEP_FROM_HZ = 300.0
    const val SWEEP_HZ_PER_SECOND = 200.0
    const val SWEEP = "0.5*sin(2*PI*(300*t+100*t*t))"
    const val SWEEP_WINDOW_SAMPLES = 480

    const val MIN_TONE = 0.05f
    const val MIN_SHIFTED_HZ = 60
    const val MAX_SHIFTED_HZ = 8_000
  }
}
