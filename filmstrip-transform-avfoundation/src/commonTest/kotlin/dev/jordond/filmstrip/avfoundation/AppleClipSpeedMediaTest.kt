package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TIMESCALE
import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetTrackSegment
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.segments
import platform.AVFoundation.tracksWithMediaType
import platform.Foundation.NSFileManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(ExperimentalForeignApi::class)
class AppleClipSpeedMediaTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a clip at a speed in the middle of the range holds its length and its pitch`() =
    runTest(timeout = TIMEOUT) {
      assertSpeed(0.7, fixture(SHORT), 2.seconds, "seventy")
      assertSpeed(1.5, fixture(SHORT), 2.seconds, "one-fifty")
    }

  @Test
  fun `a clip at the slow end of the range holds its length and its pitch`() =
    runTest(timeout = TIMEOUT) {
      assertSpeed(CLIP_SPEED_RANGE.start, fixture(SHORT), 500.milliseconds, "slowest")
    }

  @Test
  fun `a clip at the fast end of the range holds its length and its pitch`() =
    runTest(timeout = TIMEOUT) {
      assertSpeed(CLIP_SPEED_RANGE.endInclusive, fixture(LONG), 12.seconds, "fastest", MIN_FAST_TONE)
    }

  @Test
  fun `a clip at the speeds the offline mix cannot scale holds its length and its pitch`() =
    runTest(timeout = TIMEOUT) {
      listOf(14.0, 16.0, 20.0).forEach { speed ->
        assertSpeed(speed, fixture(LONG), 12.seconds, "fast-$speed", MIN_FAST_TONE)
      }
    }

  @Test
  fun `each output slot shows the source frame the shared offset reaches`() =
    runTest(timeout = TIMEOUT) {
      val written = TestScratch.directory + "filmstrip-apple-speed-indexed.mov"
      withContext(
        Dispatchers.Default,
      ) { writeOffGridClip(written, FrameRate.of(RATE), FRAMES, 1.seconds * FRAMES / RATE) }

      listOf(0.7, 1.5).forEach { speed ->
        val composition = compositionOf { clip(MediaSource.ofPath(written)) { speed(speed) } }
        val output = TestScratch.directory + "filmstrip-apple-speed-frames-$speed.mp4"
        exported(composition, output)

        val slot = (outputSlotOf(outputLengthOf(1.seconds * FRAMES / RATE, speed), FrameRate.of(RATE)) / 2)
        val time = outputSlotTime(slot, FrameRate.of(RATE))
        val shown = frameIndexOf(frameOf(output, time))
        val expected = sourceLengthOf(time, speed).toDouble(DurationUnit.SECONDS) * RATE
        withClue("slot $slot at speed $speed showed source frame $shown, expected near $expected") {
          (abs(shown - expected) <= FRAME_TOLERANCE).shouldBeTrue()
        }
        remove(output)
      }
      remove(written)
    }

  @Test
  fun `a looping clip at a speed with a held tail writes the frames of its shared length`() =
    runTest(timeout = TIMEOUT) {
      val offGrid = TestScratch.directory + "filmstrip-apple-speed-loop-clip.mov"
      withContext(Dispatchers.Default) { writeOffGridClip(offGrid, FrameRate.of(LOOP_RATE), LOOP_FRAMES, LOOP_END) }
      val composition =
        compositionOf {
          track {
            clip(MediaSource.ofPath(offGrid)) { speed(LOOP_SPEED) }
            looping()
          }
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(fixture(LONG))) { trim(TimeRange.of(Duration.ZERO, LOOP_RUN)) }
          }
        }
      val pass = outputLengthOf(LOOP_END, LOOP_SPEED)
      val laid =
        resolved(composition, FrameRate.of(LOOP_RATE))
          .tracks
          .single { it.content != TrackContent.Audio }
          .clips
      laid.first().span.duration shouldBe pass
      val output = TestScratch.directory + "filmstrip-apple-speed-loop.mp4"

      exported(composition, output, FrameRate.of(LOOP_RATE))

      val times = sampleTimesOf(output)
      withClue("a looping clip at $LOOP_SPEED wrote ${times.size} frames: $times") {
        times.size.toLong() shouldBe outputSlotOf(LOOP_RUN, FrameRate.of(LOOP_RATE))
        times.forEachIndexed { index, time ->
          (
            (
              time -
                outputSlotTime(
                  index.toLong(),
                  FrameRate.of(LOOP_RATE),
                )
            ).absoluteValue <= SLOT_ROUNDING
          ).shouldBeTrue()
        }
      }

      val first = outputSlotsOf(laid[0].span, FrameRate.of(LOOP_RATE))
      val held = outputSlotTime(first.last, FrameRate.of(LOOP_RATE))
      val reopened = outputSlotTime(outputSlotsOf(laid[1].span, FrameRate.of(LOOP_RATE)).first, FrameRate.of(LOOP_RATE))
      frameIndexOf(frameOf(output, held)) shouldBe LOOP_FRAMES - 1
      frameIndexOf(frameOf(output, reopened)) shouldBe 0

      remove(output)
      remove(offGrid)
    }

  @Test
  fun `a clip at the fast end of the range with a held tail writes the frames of its shared length`() =
    runTest(timeout = TIMEOUT) {
      val offGrid = TestScratch.directory + "filmstrip-apple-speed-fast-held-clip.mov"
      withContext(Dispatchers.Default) {
        writeOffGridClip(offGrid, FrameRate.of(FAST_SOURCE_RATE), LOOP_FRAMES, FAST_PICTURE)
      }
      val speed = CLIP_SPEED_RANGE.endInclusive
      val composition = compositionOf { clip(MediaSource.ofPath(offGrid)) { speed(speed) } }
      val length = outputLengthOf(FAST_PICTURE, speed)
      val lowered =
        withContext(Dispatchers.Default) { resolved(composition, FrameRate.of(LOOP_RATE)).toAvComposition() }
      val lastSegment =
        (lowered.composition.tracksWithMediaType(AVMediaTypeVideo).first() as AVAssetTrack)
          .segments
          .last() as AVAssetTrackSegment
      val slots = outputSlotOf(length, FrameRate.of(LOOP_RATE))
      val laidTicks =
        (
          outputSlotTime(
            slots,
            FrameRate.of(LOOP_RATE),
          ).toDouble(DurationUnit.SECONDS) * MEDIA_TIMESCALE
        ).roundToLong()
      lastSegment.timeMapping.useContents {
        withClue("the last frame read ${source.duration.value} source ticks onto ${target.duration.value}") {
          source.duration.value shouldBe 1L
          target.start.value + target.duration.value shouldBe laidTicks
        }
      }
      val output = TestScratch.directory + "filmstrip-apple-speed-fast-held.mp4"

      exported(composition, output, FrameRate.of(LOOP_RATE))

      val times = sampleTimesOf(output)
      withClue("a clip at $speed wrote ${times.size} frames: $times") {
        times.size.toLong() shouldBe outputSlotOf(length, FrameRate.of(LOOP_RATE))
        times.forEachIndexed { index, time ->
          (
            (
              time -
                outputSlotTime(
                  index.toLong(),
                  FrameRate.of(LOOP_RATE),
                )
            ).absoluteValue <= SLOT_ROUNDING
          ).shouldBeTrue()
        }
      }
      val last = outputSlotTime(times.size.toLong() - 1, FrameRate.of(LOOP_RATE))
      val reached = sourceLengthOf(last, speed).toDouble(DurationUnit.SECONDS) * FAST_SOURCE_RATE
      withClue("the last slot should reach source frame $reached") {
        (abs(frameIndexOf(frameOf(output, last)) - reached) <= FRAME_TOLERANCE).shouldBeTrue()
      }

      remove(output)
      remove(offGrid)
    }

  @Test
  fun `two clips at different speeds keep their own tone and a fade across them reads in output time`() =
    runTest(timeout = TIMEOUT) {
      val first = 1.seconds
      val second = 2.seconds
      val firstLength = outputLengthOf(first, FIRST_SPEED)
      val length = firstLength + outputLengthOf(second, SECOND_SPEED)
      val composition =
        compositionOf {
          track(TrackContent.AudioAndVideo) {
            clip(MediaSource.ofPath(fixture(SHORT))) {
              trim(TimeRange.of(Duration.ZERO, first))
              speed(FIRST_SPEED)
            }
            clip(MediaSource.ofPath(fixture(BED))) {
              trim(TimeRange.of(Duration.ZERO, second))
              speed(SECOND_SPEED)
            }
            fadeIn(length)
          }
        }
      composition.duration shouldBe length
      val output = TestScratch.directory + "filmstrip-apple-speed-two-clips.mp4"

      exported(composition, output)

      val audio = audioOf(output)
      val written = audio.samples.size.toDouble() / audio.sampleRate
      withClue("wrote $written s of audio against $length") {
        (abs(written - length.toDouble(DurationUnit.SECONDS)) <= AUDIO_LENGTH_TOLERANCE_SECONDS).shouldBeTrue()
      }

      val firstAt = firstLength / 2
      val secondAt = firstLength + (length - firstLength) / 2
      val firstTone = audio.toneOver(firstAt - TONE_WINDOW / 2, TONE_WINDOW, PRIMARY_HZ)
      val secondTone = audio.toneOver(secondAt - TONE_WINDOW / 2, TONE_WINDOW, BED_HZ)
      withClue("the first clip read $firstTone and the second read $secondTone") {
        (audio.toneOver(firstAt - TONE_WINDOW / 2, TONE_WINDOW, BED_HZ) < firstTone / 2).shouldBeTrue()
        (audio.toneOver(secondAt - TONE_WINDOW / 2, TONE_WINDOW, PRIMARY_HZ) < secondTone / 2).shouldBeTrue()
      }

      val early = firstLength / 4
      val late = firstLength * 3 / 4
      val earlyTone = audio.toneOver(early - TONE_WINDOW / 2, TONE_WINDOW, PRIMARY_HZ)
      val lateTone = audio.toneOver(late - TONE_WINDOW / 2, TONE_WINDOW, PRIMARY_HZ)
      withClue("the fade read $earlyTone at $early and $lateTone at $late") {
        val ratio = earlyTone / lateTone
        (abs(ratio - early / late) <= FADE_RATIO_TOLERANCE).shouldBeTrue()
      }
      remove(output)
    }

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

      exported(ramped(picture, sweep), output)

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

      remove(output)
      remove(picture)
      remove(sweep)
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

      exported(ramped(picture, tone), output)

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

      remove(output)
      remove(picture)
      remove(tone)
    }

  @Test
  fun `an export reports its start once whether or not it renders first`() =
    runTest(timeout = TIMEOUT) {
      listOf(1.0, 1.5).forEach { speed ->
        val statuses =
          withContext(Dispatchers.Default) {
            val composition = compositionOf { clip(MediaSource.ofPath(fixture(SHORT))) { speed(speed) } }
            val sink = MediaSink.ofPath(TestScratch.directory + "filmstrip-apple-speed-started-$speed.mp4")
            filmstrip.export(composition, ExportSpec(frameRate = FrameRate.of(RATE)), sink).toList()
          }
        withClue("at speed $speed") {
          statuses.count { it == ExportStatus.Started } shouldBe 1
          statuses.indexOfFirst { it == ExportStatus.Started } shouldBe
            statuses.indexOfFirst { it !is ExportStatus.Adjusted }
        }
      }
    }

  private suspend fun resolved(
    composition: Composition,
    rate: FrameRate = FrameRate.of(RATE),
  ): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, ExportSpec(frameRate = rate))) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private suspend fun assertSpeed(
    speed: Double,
    source: String,
    sourceLength: Duration,
    name: String,
    minTone: Float = MIN_TONE,
  ) {
    val composition =
      compositionOf {
        clip(MediaSource.ofPath(source)) {
          trim(TimeRange.of(Duration.ZERO, sourceLength))
          speed(speed)
        }
      }
    val length = outputLengthOf(sourceLength, speed)
    composition.duration shouldBe length
    val output = TestScratch.directory + "filmstrip-apple-speed-$name.mp4"

    exported(composition, output)

    val times = sampleTimesOf(output)
    withClue("speed $speed wrote ${times.size} frames: $times") {
      times.size.toLong() shouldBe outputSlotOf(length, FrameRate.of(RATE))
      times.forEachIndexed { index, time ->
        ((time - outputSlotTime(index.toLong(), FrameRate.of(RATE))).absoluteValue <= SLOT_ROUNDING).shouldBeTrue()
      }
    }

    val audio = audioOf(output)
    val written = audio.samples.size.toDouble() / audio.sampleRate
    val expected = length.toDouble(DurationUnit.SECONDS)
    withClue("speed $speed wrote $written s of audio, expected $expected s") {
      (abs(written - expected) <= AUDIO_LENGTH_TOLERANCE_SECONDS).shouldBeTrue()
    }

    val opens = length / 2 - TONE_WINDOW / 2
    val tone = audio.toneOver(opens, TONE_WINDOW, PRIMARY_HZ)
    val shifted = audio.toneOver(opens, TONE_WINDOW, shiftedHz(speed))
    withClue("speed $speed read $tone at $PRIMARY_HZ Hz and $shifted at the shifted pitch") {
      (tone > minTone).shouldBeTrue()
      (shifted < tone / 2).shouldBeTrue()
    }

    remove(output)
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

  private fun shiftedHz(speed: Double): Int = (PRIMARY_HZ * speed).toInt().coerceIn(MIN_SHIFTED_HZ, MAX_SHIFTED_HZ)

  private suspend fun exported(
    composition: Composition,
    output: String,
    rate: FrameRate = FrameRate.of(RATE),
  ) = withContext(Dispatchers.Default) {
    val statuses = filmstrip.export(composition, ExportSpec(frameRate = rate), MediaSink.ofPath(output)).toList()
    when (val finished = statuses.last()) {
      is ExportStatus.Failure -> error(finished.error.message)
      else -> finished.shouldBeInstanceOf<ExportStatus.Success>()
    }
  }

  private fun remove(path: String) {
    NSFileManager.defaultManager.removeItemAtPath(path, error = null)
  }

  private companion object {
    val TIMEOUT = 3.minutes
    const val SHORT = "apple_export_a.mp4"
    const val LONG = "apple_export_long.mp4"
    const val BED = "tone_bed_880.mp4"
    const val FIRST_SPEED = 0.7
    const val SECOND_SPEED = 1.5
    const val BED_HZ = 880
    const val FADE_RATIO_TOLERANCE = 0.08
    const val RATE = 30
    const val LOOP_RATE = 25
    const val LOOP_FRAMES = 26
    const val FAST_SOURCE_RATE = 3
    val FAST_PICTURE = 8_958.milliseconds
    const val LOOP_SPEED = 0.7
    val LOOP_END = 1_030.milliseconds
    val LOOP_RUN = 3_090.milliseconds
    const val FRAMES = 27
    const val FRAME_TOLERANCE = 1.5
    const val PRIMARY_HZ = 440
    const val MIN_TONE = 0.05f

    const val MIN_FAST_TONE = 0.02f
    const val MIN_SHIFTED_HZ = 60
    const val MAX_SHIFTED_HZ = 8_000
    const val AUDIO_LENGTH_TOLERANCE_SECONDS = 2.0 * 1024 / 48_000
    val TONE_WINDOW = 100.milliseconds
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
