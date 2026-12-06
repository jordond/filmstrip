package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class BrowserTransitionAudioMediaTest {
  @Test
  fun aCutDissolveAtTheEdgesOfATrackStepsTheSoundAtTheMiddleOfItsWindow() =
    runTest {
      val cut = Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.Cut)
      val clip = Clip(toneSource()).withTransitionIn(cut).withTransitionOut(cut)

      val read = readOf(Composition(listOf(Track(listOf(clip)))))
      val resolved = read.clips.single()
      val times = listOf(WINDOW / 4, WINDOW * 3 / 4, CLIP - WINDOW * 3 / 4, CLIP - WINDOW / 4)

      times.map { resolved.gain.gainAt(it) } shouldBe listOf(0f, 1f, 1f, 0f)
      times.forEach { read.assertLevel(resolved, it) }
    }

  @Test
  fun anEqualPowerFadeThroughDipsTheSoundOutAndBackInAlongTheResolvedGain() =
    runTest {
      val fade = Transition(TransitionKind.FadeThrough(ArgbColor.Black), WINDOW)
      val source = toneSource()
      val composition = Composition(listOf(Track(listOf(Clip(source), Clip(source).withTransitionIn(fade)))))

      val read = readOf(composition)
      val (first, second) = read.clips
      val out = first.transitionOut.shouldNotBeNull().window
      val into = second.transitionIn.shouldNotBeNull().window
      val half = WINDOW / 2

      listOf(
        first to out.start + half / 4,
        first to out.start + half * 3 / 4,
        second to into.start + half / 4,
        second to into.start + half * 3 / 4,
      ).forEach { (clip, at) -> read.assertLevel(clip, at - clip.span.start) }
    }

  private suspend fun readOf(composition: Composition): Read {
    val engine =
      webCodecsExportEngine(
        components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
        prober = BrowserProber(),
      )
    val clips =
      engine
        .resolve(composition, autoAudioSpec())
        .shouldBeInstanceOf<ResolveResult.Resolved>()
        .composition.tracks
        .first()
        .clips
    val audio = decodeAudioSamples(outputOf(exportOf(composition, MediaSink.Uri(""), autoAudioSpec())))
    return Read(clips, audio)
  }

  private suspend fun toneSource(): MediaSource =
    MediaSource.ofBytes(
      makeClipWithAudio(frames = CLIP_FRAMES, frameRate = FrameRate.of(RATE), toneHzAt = { TONE_HZ.toDouble() }),
    )

  private class Read(
    val clips: List<ResolvedClip>,
    val audio: DecodedSamples,
  ) {
    private val reference: Float =
      clips.first().let { clip ->
        val at = clip.outputDuration / 2
        amplitudeAt(clip.span.start + at) / clip.gain.gainAt(at)
      }

    fun assertLevel(
      clip: ResolvedClip,
      at: Duration,
    ) {
      val expected = clip.gain.gainAt(at)
      val measured = amplitudeAt(clip.span.start + at) / reference
      withClue("at $at the sound read $measured against $expected from the resolved gain") {
        (abs(measured - expected) <= DRIFT) shouldBe true
      }
    }

    private fun amplitudeAt(at: Duration): Float {
      val rate = audio.sampleRate
      val length = (READ.inWholeMilliseconds * rate / 1000).toInt()
      return ToneAnalysis.amplitudeOver(
        samples = audio.samples,
        from = (at.inWholeMilliseconds * rate / 1000).toInt() - length / 2,
        length = length,
        frequencyHz = TONE_HZ,
        sampleRate = rate,
      )
    }
  }

  private companion object {
    const val RATE = 30
    const val CLIP_FRAMES = 120
    const val TONE_HZ = 440
    const val DRIFT = 0.1f
    val CLIP = 4.seconds
    val WINDOW = 1.seconds
    val READ = 60.milliseconds
  }
}
