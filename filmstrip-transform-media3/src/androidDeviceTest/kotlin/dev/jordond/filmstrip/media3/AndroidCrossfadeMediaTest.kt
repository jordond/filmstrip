package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.test.ToneAnalysis.MEASURED_GAIN_TOLERANCE
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidCrossfadeMediaTest : AndroidExportCase(Media3RoutePicker.Device) {
  private val spec = ExportSpec(heightPx = 240)

  @Test
  fun anEqualPowerCrossfadeOfTwoNoisesSumsTheirPowerAlongBothGains() =
    runTest(timeout = TIMEOUT) {
      val crossfade = crossfaded(Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.EqualPower))
      crossfade.assertQuarters()
    }

  @Test
  fun aLinearCrossfadeOfTwoNoisesSumsTheirPowerAlongBothGains() =
    runTest(timeout = TIMEOUT) {
      val crossfade = crossfaded(Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.Linear))
      crossfade.assertQuarters()
    }

  @Test
  fun aCrossfadeWithASpeedRampedClipOnOneSideStillFollowsBothGains() =
    runTest(timeout = TIMEOUT) {
      val ramp = ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(1.seconds, 2.0)))
      val crossfade =
        crossfaded(Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.EqualPower), firstSpeed = ramp)
      crossfade.assertQuarters()
    }

  @Test
  fun aCutCrossfadeReadsOneClipAloneAtAQuarterAndAtThreeQuarters() =
    runTest(timeout = TIMEOUT) {
      val crossfade = crossfaded(Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.Cut))
      val quarter = crossfade.window.start + WINDOW * QUARTER
      val threeQuarters = crossfade.window.start + WINDOW * THREE_QUARTERS
      crossfade.first.gain.gainAt(quarter - crossfade.first.span.start) shouldBe 1f
      crossfade.second.gain.gainAt(quarter - crossfade.second.span.start) shouldBe 0f
      crossfade.first.gain.gainAt(threeQuarters - crossfade.first.span.start) shouldBe 0f
      crossfade.second.gain.gainAt(threeQuarters - crossfade.second.span.start) shouldBe 1f
      crossfade.assertQuarters()
    }

  @Test
  fun aGapOnOneAudioSequenceMixesSampleAccuratelyAgainstASoundingItemOnAnother() =
    runTest(timeout = TIMEOUT) {
      val crossfade = crossfaded(Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.Cut))
      val middle = crossfade.window.start + WINDOW / 2
      val second = crossfade.second

      val after = crossfade.written.correlationWith(NOISE_SECOND, second, middle + CORRELATION_SKIP)
      val before = crossfade.written.correlationWith(NOISE_SECOND, second, middle - CORRELATION_SPAN - CORRELATION_SKIP)
      withClue("the second clip correlates at ${after.toList()} after its step and $before before it") {
        LAGS[after.withIndex().maxBy { it.value }.index] shouldBe 0
        (after[LAGS.indexOf(0)] > CORRELATED) shouldBe true
        (abs(before[LAGS.indexOf(0)]) < UNCORRELATED) shouldBe true
      }
    }

  private suspend fun crossfaded(
    transition: Transition,
    firstSpeed: ClipSpeed? = null,
  ): Crossfade {
    val first = noiseFile(NOISE_FIRST)
    val second = noiseFile(NOISE_SECOND)
    val edit: Composition =
      compositionOf {
        clip(probe.fixture(CLIP_LONG)) {
          trim(Duration.ZERO, PICTURE_LENGTH)
          audio(AudioLevel.Mute)
        }
        track(TrackContent.Audio) {
          clip(MediaSource.ofPath(first.path)) {
            trim(Duration.ZERO, CLIP_LENGTH)
            firstSpeed?.let { speed(it) }
          }
          clip(MediaSource.ofPath(second.path)) {
            trim(Duration.ZERO, CLIP_LENGTH)
            transitionIn(transition)
          }
        }
      }
    val (one, two) = lowered(edit, spec).tracks[1].clips
    val window = checkNotNull(two.transitionIn).window
    val written = decodeAudio(probe.export(probe.plan(edit, spec)))
    written.sampleRate shouldBe SAMPLE_RATE
    return Crossfade(one, two, window, written)
  }

  private fun Crossfade.assertQuarters() {
    val aloneFirst = first.span.start + ALONE_AT
    val aloneSecond = second.span.start + second.outputDuration - ALONE_AT
    val unityFirst = written.rmsAt(aloneFirst) / first.gain.gainAt(aloneFirst - first.span.start)
    val unitySecond = written.rmsAt(aloneSecond) / second.gain.gainAt(aloneSecond - second.span.start)
    val unity = (unityFirst + unitySecond) / 2

    listOf(QUARTER, HALF, THREE_QUARTERS).forEach { share ->
      val at = window.start + WINDOW * share
      val expected = expectedRms(at, unityFirst, unitySecond)
      val measured = written.rmsAt(at)
      withClue("at $at the noise read $measured against $expected from both resolved gains") {
        (abs(measured - expected) / unity <= MEASURED_GAIN_TOLERANCE) shouldBe true
      }
    }
  }

  private fun Crossfade.expectedRms(
    at: Duration,
    unityFirst: Float,
    unitySecond: Float,
  ): Float {
    var power = 0.0
    repeat(POWER_STEPS) { step ->
      val t = at - READ_WINDOW / 2 + READ_WINDOW * (step + 0.5) / POWER_STEPS
      val one = first.gain.gainAt(t - first.span.start) * unityFirst
      val two = second.gain.gainAt(t - second.span.start) * unitySecond
      power += one * one + two * two
    }
    return sqrt(power / POWER_STEPS).toFloat()
  }

  private fun DecodedAudio.rmsAt(at: Duration): Float =
    ToneAnalysis.rmsOver(samples, framesIn(at - READ_WINDOW / 2), framesIn(READ_WINDOW))

  private fun DecodedAudio.correlationWith(
    seed: Long,
    clip: ResolvedClip,
    from: Duration,
  ): FloatArray {
    val start = framesIn(from)
    val length = framesIn(CORRELATION_SPAN)
    val source = noise(seed, framesIn(CLIP_LENGTH))
    val clipStart = framesIn(clip.span.start)
    return FloatArray(LAGS.size) { slot ->
      var cross = 0.0
      var heard = 0.0
      var known = 0.0
      for (frame in start until start + length) {
        val out = samples[frame].toDouble()
        val reference = source[frame - clipStart - LAGS[slot]].toDouble()
        cross += out * reference
        heard += out * out
        known += reference * reference
      }
      (cross / sqrt(heard * known)).toFloat()
    }
  }

  private fun noiseFile(seed: Long): File {
    val file = File(probe.context.cacheDir, "crossfade-noise-$seed.wav")
    val samples = noise(seed, framesIn(NOISE_LENGTH))
    val pcm = ByteBuffer.allocate(samples.size * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    samples.forEach { pcm.putShort((it * NOISE_PEAK).roundToInt().toShort()) }
    val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray()).putInt(WAV_HEADER_BYTES - RIFF_PREFIX_BYTES + pcm.capacity())
    header
      .put("WAVEfmt ".toByteArray())
      .putInt(PCM_FORMAT_BYTES)
      .putShort(PCM_TAG)
      .putShort(1)
    header.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * Short.SIZE_BYTES).putShort(Short.SIZE_BYTES.toShort())
    header.putShort(Short.SIZE_BITS.toShort())
    header.put("data".toByteArray()).putInt(pcm.capacity())
    ByteArrayOutputStream().use { out ->
      out.write(header.array())
      out.write(pcm.array())
      file.writeBytes(out.toByteArray())
    }
    return file
  }

  private fun noise(
    seed: Long,
    frames: Int,
  ): FloatArray {
    val random = Random(seed)
    return FloatArray(frames) { random.nextFloat() * 2f - 1f }
  }

  private fun framesIn(time: Duration): Int = (time.inWholeNanoseconds * SAMPLE_RATE / NANOS_PER_SECOND).toInt()

  private class Crossfade(
    val first: ResolvedClip,
    val second: ResolvedClip,
    val window: TimeRange,
    val written: DecodedAudio,
  )

  private companion object {
    val WINDOW = 1.seconds
    val CLIP_LENGTH = 2500.milliseconds
    val NOISE_LENGTH = 3.seconds
    val PICTURE_LENGTH = 4.seconds
    val READ_WINDOW = 100.milliseconds
    val ALONE_AT = 400.milliseconds
    val CORRELATION_SPAN = 100.milliseconds
    val CORRELATION_SKIP = 20.milliseconds
    val LAGS = (-3..3).toList()
    const val NOISE_FIRST = 11L
    const val NOISE_SECOND = 23L
    const val SAMPLE_RATE = 48_000
    const val NOISE_PEAK = 12_000f
    const val NANOS_PER_SECOND = 1_000_000_000L
    const val POWER_STEPS = 10
    const val QUARTER = 0.25
    const val HALF = 0.5
    const val THREE_QUARTERS = 0.75
    const val CORRELATED = 0.3f
    const val UNCORRELATED = 0.1f
    const val WAV_HEADER_BYTES = 44
    const val RIFF_PREFIX_BYTES = 8
    const val PCM_FORMAT_BYTES = 16
    const val PCM_TAG: Short = 1
  }
}
