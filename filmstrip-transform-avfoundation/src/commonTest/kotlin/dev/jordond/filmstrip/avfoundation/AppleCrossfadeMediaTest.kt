package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.test.ToneAnalysis.MEASURED_GAIN_TOLERANCE
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.writeToFile
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleCrossfadeMediaTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }
  private val picture = MediaSource.ofPath(fixture(PICTURE))
  private val files = mutableListOf<String>()

  @AfterTest
  fun removeFiles() {
    files.forEach { NSFileManager.defaultManager.removeItemAtPath(it, error = null) }
  }

  @Test
  fun `an equal power crossfade of two noises sums their power along both gains`() =
    runTest(timeout = TIMEOUT) {
      crossfaded(Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.EqualPower)).assertQuarters()
    }

  @Test
  fun `a linear crossfade of two noises sums their power along both gains`() =
    runTest(timeout = TIMEOUT) {
      crossfaded(Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.Linear)).assertQuarters()
    }

  @Test
  fun `a crossfade of two clips on a held speed ramp keeps a rendered file on each lane and follows both gains`() =
    runTest(timeout = TIMEOUT) {
      val ramp = ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.5), SpeedPoint(1.seconds, 1.5)))
      val transition = Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.EqualPower)

      crossfaded(transition, firstSpeed = ramp, secondSpeed = ramp).assertQuarters()
    }

  @Test
  fun `an audio only export of a crossfade follows both gains`() =
    runTest(timeout = TIMEOUT) {
      val transition = Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.EqualPower)

      crossfaded(transition, audioOnly = true).assertQuarters()
    }

  @Test
  fun `a looping track crossfades each pass into the next along both gains`() =
    runTest(timeout = TIMEOUT) {
      val transition = Transition(TransitionKind.Dissolve, LOOP_WINDOW, audio = AudioCrossfade.EqualPower)

      crossfaded(transition, looping = true).assertQuarters()
    }

  @Test
  fun `a cut crossfade reads the outgoing clip alone at a quarter and the incoming clip alone at three quarters`() =
    runTest(timeout = TIMEOUT) {
      val crossfade = crossfaded(Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.Cut))
      val length = crossfade.length
      val quarter = crossfade.window.start + length * QUARTER
      val threeQuarters = crossfade.window.start + length * THREE_QUARTERS

      crossfade.first.gain.gainAt(quarter - crossfade.first.span.start) shouldBe 1f
      crossfade.second.gain.gainAt(quarter - crossfade.second.span.start) shouldBe 0f
      crossfade.first.gain.gainAt(threeQuarters - crossfade.first.span.start) shouldBe 0f
      crossfade.second.gain.gainAt(threeQuarters - crossfade.second.span.start) shouldBe 1f
      crossfade.assertQuarters()
    }

  private suspend fun crossfaded(
    transition: Transition,
    firstSpeed: ClipSpeed? = null,
    secondSpeed: ClipSpeed? = null,
    audioOnly: Boolean = false,
    looping: Boolean = false,
  ): Crossfade {
    val first = MediaSource.ofPath(noiseFile(NOISE_FIRST))
    val second = MediaSource.ofPath(noiseFile(NOISE_SECOND))
    val edit =
      compositionOf {
        clip(picture) {
          trim(Duration.ZERO..<PICTURE_LENGTH)
          audio(AudioLevel.Mute)
        }
        track(TrackContent.Audio) {
          if (looping) {
            looping()
            clip(first) {
              trim(Duration.ZERO..<LOOP_LENGTH)
              transitionIn(transition)
            }
          } else {
            clip(first) {
              trim(Duration.ZERO..<CLIP_LENGTH)
              firstSpeed?.let { speed(it) }
            }
            clip(second) {
              trim(Duration.ZERO..<CLIP_LENGTH)
              secondSpeed?.let { speed(it) }
              transitionIn(transition)
            }
          }
        }
        if (audioOnly) audio(AudioSpec.AudioOnly)
      }
    return withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      val clips =
        when (val result = avFoundationExportEngine(components).resolve(edit, SPEC)) {
          is ResolveResult.Refused -> error(result.error.message)
          is ResolveResult.Resolved -> result.composition.tracks[1].clips
        }
      val path = TestScratch.directory + "filmstrip-apple-crossfade-" + NSUUID().UUIDString + ".mp4"
      files += path
      filmstrip.exportOrFail(edit, SPEC, path)
      Crossfade(clips, audioOf(path).also { it.sampleRate shouldBe SAMPLE_RATE })
    }
  }

  private fun Crossfade.assertQuarters() {
    val unityFirst = unityOf(0)
    val unitySecond = unityOf(1)
    val unity = (unityFirst + unitySecond) / 2

    listOf(QUARTER, HALF, THREE_QUARTERS).forEach { share ->
      val at = window.start + length * share
      val expected = expectedRms(at, unityFirst, unitySecond)
      val measured = rmsAt(at)
      withClue("at $at the noise read $measured against $expected from both resolved gains") {
        (abs(measured - expected) / unity <= MEASURED_GAIN_TOLERANCE) shouldBe true
      }
    }
  }

  private fun Crossfade.unityOf(index: Int): Float {
    val clip = clips[index]
    val opens = maxOf(clip.span.start, clip.transitionIn?.window?.endOf() ?: Duration.ZERO)
    val closes =
      clips
        .getOrNull(index + 1)
        ?.transitionIn
        ?.window
        ?.start ?: clip.span.endOf()
    val at = (opens + closes) / 2
    return rmsAt(at) / clip.gain.gainAt(at - clip.span.start)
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

  private fun Crossfade.rmsAt(at: Duration): Float =
    ToneAnalysis.rmsOver(audio.samples, framesIn(at - READ_WINDOW / 2), framesIn(READ_WINDOW))

  private fun noiseFile(seed: Int): String {
    val random = Random(seed)
    val frames = framesIn(NOISE_LENGTH)
    val bytes = ByteArray(WAV_HEADER_BYTES + frames * Short.SIZE_BYTES)
    wavHeader(frames * Short.SIZE_BYTES).copyInto(bytes)
    repeat(frames) { frame ->
      val sample = ((random.nextFloat() * 2f - 1f) * NOISE_PEAK).roundToInt()
      bytes[WAV_HEADER_BYTES + frame * 2] = sample.toByte()
      bytes[WAV_HEADER_BYTES + frame * 2 + 1] = (sample shr Byte.SIZE_BITS).toByte()
    }
    val path = TestScratch.directory + "filmstrip-apple-crossfade-noise-" + NSUUID().UUIDString + ".wav"
    files += path
    bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }.writeToFile(path, true)
    return path
  }

  private fun wavHeader(dataBytes: Int): ByteArray {
    val header = ArrayList<Byte>()

    fun text(value: String) = value.forEach { header += it.code.toByte() }

    fun number(
      value: Int,
      bytes: Int,
    ) = repeat(bytes) { header += (value shr (it * Byte.SIZE_BITS)).toByte() }
    text("RIFF")
    number(WAV_HEADER_BYTES - RIFF_PREFIX_BYTES + dataBytes, Int.SIZE_BYTES)
    text("WAVEfmt ")
    number(PCM_FORMAT_BYTES, Int.SIZE_BYTES)
    number(1, Short.SIZE_BYTES)
    number(1, Short.SIZE_BYTES)
    number(SAMPLE_RATE, Int.SIZE_BYTES)
    number(SAMPLE_RATE * Short.SIZE_BYTES, Int.SIZE_BYTES)
    number(Short.SIZE_BYTES, Short.SIZE_BYTES)
    number(Short.SIZE_BITS, Short.SIZE_BYTES)
    text("data")
    number(dataBytes, Int.SIZE_BYTES)
    return header.toByteArray()
  }

  private fun TimeRange.endOf(): Duration = checkNotNull(endExclusive) { "a laid span carries an end" }

  private fun framesIn(time: Duration): Int = (time.inWholeMicroseconds * SAMPLE_RATE / MICROSECONDS).toInt()

  private class Crossfade(
    val clips: List<ResolvedClip>,
    val audio: AudioProbe,
  ) {
    val first: ResolvedClip = clips[0]
    val second: ResolvedClip = clips[1]
    val window: TimeRange = checkNotNull(second.transitionIn).window
    val length: Duration = checkNotNull(window.duration)
  }

  private companion object {
    val TIMEOUT = 5.minutes
    const val PICTURE = "apple_export_long.mp4"
    val WINDOW = 1.seconds
    val LOOP_WINDOW = 500.milliseconds
    val CLIP_LENGTH = 2500.milliseconds
    val LOOP_LENGTH = 2.seconds
    val NOISE_LENGTH = 3.seconds
    val PICTURE_LENGTH = 4.seconds
    val READ_WINDOW = 100.milliseconds
    val SPEC = ExportSpec(heightPx = 180)
    const val NOISE_FIRST = 11
    const val NOISE_SECOND = 23
    const val SAMPLE_RATE = 48_000
    const val NOISE_PEAK = 12_000f
    const val MICROSECONDS = 1_000_000L
    const val POWER_STEPS = 10
    const val QUARTER = 0.25
    const val HALF = 0.5
    const val THREE_QUARTERS = 0.75
    const val WAV_HEADER_BYTES = 44
    const val RIFF_PREFIX_BYTES = 8
    const val PCM_FORMAT_BYTES = 16
  }
}
