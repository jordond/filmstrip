package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.test.ToneAnalysis.MEASURED_GAIN_TOLERANCE
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidTransitionAudioMediaTest : AndroidExportCase(Media3RoutePicker.Device) {
  private val spec = ExportSpec(heightPx = 240)

  @Test
  fun aCutDissolveAtTheEdgesOfATrackStepsTheSoundAtTheMiddleOfItsWindow() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixtureFile(CLIP_LONG)
      val cut = Transition(TransitionKind.Dissolve, 1.seconds, audio = AudioCrossfade.Cut)
      val edit =
        compositionOf {
          clip(MediaSource.ofPath(source.path)) {
            trim(Duration.ZERO, FOUR_SECONDS)
            transitionIn(cut)
            transitionOut(cut)
          }
        }

      val clip =
        lowered(edit, spec)
          .tracks
          .single()
          .clips
          .single()
      clip.gain.gainAt(250.milliseconds) shouldBe 0f
      clip.gain.gainAt(750.milliseconds) shouldBe 1f
      clip.gain.gainAt(3_250.milliseconds) shouldBe 1f
      clip.gain.gainAt(3_750.milliseconds) shouldBe 0f

      val written = decodeAudio(probe.export(probe.plan(edit, spec)))
      val unity = written.unityFor(clip)
      listOf(250.milliseconds, 750.milliseconds, 3_250.milliseconds, 3_750.milliseconds).forEach { at ->
        written.assertGain(clip, at, unity)
      }
    }

  @Test
  fun anEqualPowerFadeThroughDipsTheSoundOutAndBackInAlongTheResolvedGain() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixtureFile(CLIP_LONG)
      val edit =
        compositionOf {
          clip(MediaSource.ofPath(source.path)) { trim(Duration.ZERO, FOUR_SECONDS) }
          clip(MediaSource.ofPath(source.path)) {
            trim(Duration.ZERO, FOUR_SECONDS)
            transitionIn(Transition(TransitionKind.FadeThrough(ArgbColor.Black), 1.seconds))
          }
        }

      val (first, second) = lowered(edit, spec).tracks.single().clips
      val out = checkNotNull(first.transitionOut).window
      val into = checkNotNull(second.transitionIn).window

      val written = decodeAudio(probe.export(probe.plan(edit, spec)))
      val unity = written.unityFor(first)
      listOf(
        first to out.start + HALF * QUARTER,
        first to out.start + HALF * THREE_QUARTERS,
        second to into.start + HALF * QUARTER,
        second to into.start + HALF * THREE_QUARTERS,
      ).forEach { (clip, at) -> written.assertGain(clip, at, unity) }
    }

  private fun DecodedAudio.unityFor(clip: ResolvedClip): Float {
    val at = clip.span.start + clip.outputDuration / 2
    return amplitudeOver(at - READ_WINDOW / 2, READ_WINDOW, PRIMARY_HZ) / clip.gain.gainAt(at - clip.span.start)
  }

  private fun DecodedAudio.assertGain(
    clip: ResolvedClip,
    at: Duration,
    unity: Float,
  ) {
    val expected = clip.gain.gainAt(at - clip.span.start)
    val measured = amplitudeOver(at - READ_WINDOW / 2, READ_WINDOW, PRIMARY_HZ) / unity
    withClue("at $at the sound read $measured against $expected from the resolved gain") {
      (abs(measured - expected) <= MEASURED_GAIN_TOLERANCE) shouldBe true
    }
  }

  private companion object {
    val FOUR_SECONDS = 4.seconds
    val HALF = 500.milliseconds
    val READ_WINDOW = 50.milliseconds
    const val QUARTER = 0.25
    const val THREE_QUARTERS = 0.75
  }
}
