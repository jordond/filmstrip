package dev.jordond.filmstrip.player

import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.preview.KeySeekReach
import dev.jordond.filmstrip.player.internal.Media3PreviewPlan
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.previewPlayerBuilder
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.test.ToneAnalysis.MEASURED_GAIN_TOLERANCE
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(ExperimentalFilmstripApi::class, ExperimentalApi::class)
class AndroidPreviewCrossfadeMediaTest {
  @Test
  fun anEqualPowerCrossfadePlaysBothGainsAtAQuarterAHalfAndThreeQuarters() =
    runTest(timeout = TIMEOUT) {
      heardCrossfade(AudioCrossfade.EqualPower).assertQuarters()
    }

  @Test
  fun aLinearCrossfadePlaysBothGainsAtAQuarterAHalfAndThreeQuarters() =
    runTest(timeout = TIMEOUT) {
      heardCrossfade(AudioCrossfade.Linear).assertQuarters()
    }

  private suspend fun heardCrossfade(audio: AudioCrossfade): Crossfade {
    val first = noiseFile(NOISE_FIRST)
    val second = noiseFile(NOISE_SECOND)
    val edit: Composition =
      compositionOf {
        clip(androidFixture(PICTURE)) {
          trim(Duration.ZERO, PICTURE_LENGTH)
          audio(AudioLevel.Mute)
        }
        track(TrackContent.Audio) {
          clip(MediaSource.ofPath(first.path)) { trim(Duration.ZERO, CLIP_LENGTH) }
          clip(MediaSource.ofPath(second.path)) {
            trim(Duration.ZERO, CLIP_LENGTH)
            transitionIn(Transition(TransitionKind.Dissolve, WINDOW, audio = audio))
          }
        }
      }
    val plan = planOf(edit)
    val (one, two) = plan.resolved.tracks[1].clips
    val composition = plan.resolved.toMedia3PreviewOnDeviceRoute(plan.bounds).composition
    val heard =
      withContext(Dispatchers.IO) {
        playedThrough(composition) { looper -> previewPlayerBuilder(contractContext(), looper, KeySeekReach()) }
      }
    return Crossfade(one, two, checkNotNull(two.transitionIn).window, heard)
  }

  private suspend fun planOf(edit: Composition): Media3PreviewPlan =
    withContext(Dispatchers.Default) {
      Media3PreviewPlanner(
        CONTRACT_COMPONENTS,
        routes = contractRoutes(),
      ).plan(edit, PreviewQualityPolicy.Full, ExportSpec())
    }.shouldBeInstanceOf<PlanResult.Ready<Media3PreviewPlan>>().plan

  private fun Crossfade.assertQuarters() {
    val aloneFirst = first.span.start + ALONE_AT
    val aloneSecond = second.span.start + second.outputDuration - ALONE_AT
    val unityFirst = rmsAt(aloneFirst) / first.gain.gainAt(aloneFirst - first.span.start)
    val unitySecond = rmsAt(aloneSecond) / second.gain.gainAt(aloneSecond - second.span.start)
    val unity = (unityFirst + unitySecond) / 2

    listOf(QUARTER, HALF, THREE_QUARTERS).forEach { share ->
      val at = window.start + WINDOW * share
      val expected = expectedRms(at, unityFirst, unitySecond)
      val measured = rmsAt(at)
      withClue("at $at the preview played $measured against $expected from both resolved gains") {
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

  private fun Crossfade.rmsAt(at: Duration): Float {
    val rate = heard.sampleRate
    return ToneAnalysis.rmsOver(heard.samples, framesIn(at - READ_WINDOW / 2, rate), framesIn(READ_WINDOW, rate))
  }

  private fun noiseFile(seed: Long): File {
    val file = File(contractContext().cacheDir, "preview-crossfade-noise-$seed.wav")
    val random = Random(seed)
    val samples = FloatArray(framesIn(NOISE_LENGTH, SAMPLE_RATE)) { random.nextFloat() * 2f - 1f }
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

  private fun framesIn(
    time: Duration,
    rate: Int,
  ): Int = (time.toDouble(DurationUnit.SECONDS) * rate).toInt()

  private class Crossfade(
    val first: ResolvedClip,
    val second: ResolvedClip,
    val window: TimeRange,
    val heard: HeardAudio,
  )

  private companion object {
    val TIMEOUT = 3.minutes
    val WINDOW = 1.seconds
    val CLIP_LENGTH = 2500.milliseconds
    val NOISE_LENGTH = 3.seconds
    val PICTURE_LENGTH = 4.seconds
    val READ_WINDOW = 100.milliseconds
    val ALONE_AT = 400.milliseconds
    const val PICTURE = "apple_export_long.mp4"
    const val NOISE_FIRST = 11L
    const val NOISE_SECOND = 23L
    const val SAMPLE_RATE = 48_000
    const val NOISE_PEAK = 12_000f
    const val POWER_STEPS = 10
    const val QUARTER = 0.25
    const val HALF = 0.5
    const val THREE_QUARTERS = 0.75
    const val WAV_HEADER_BYTES = 44
    const val RIFF_PREFIX_BYTES = 8
    const val PCM_FORMAT_BYTES = 16
    const val PCM_TAG: Short = 1
  }
}
