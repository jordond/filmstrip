package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.decodedAudio
import dev.jordond.filmstrip.ffmpeg.support.levelAt
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegTransitionAudioMediaTest {
  private val fixture = FfmpegExportFixture()
  private val spec = ExportSpec(heightPx = 240)

  @Test
  fun `a cut dissolve at the edges of a track steps the sound at the middle of its window`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val source = MediaSource.ofPath(fixture.long.absolutePath)
      val cut = Transition(TransitionKind.Dissolve, 1.seconds, audio = AudioCrossfade.Cut)
      val composition =
        compositionOf {
          clip(source) {
            trim(Duration.ZERO..<4.seconds)
            transitionIn(cut)
            transitionOut(cut)
          }
        }

      val read = readOf(composition, source)
      val clip = read.clips.single()

      clip.gain.gainAt(250.milliseconds) shouldBe 0f
      clip.gain.gainAt(750.milliseconds) shouldBe 1f
      clip.gain.gainAt(3_250.milliseconds) shouldBe 1f
      clip.gain.gainAt(3_750.milliseconds) shouldBe 0f
      listOf(250.milliseconds, 750.milliseconds, 3_250.milliseconds, 3_750.milliseconds).forEach { at ->
        read.assertLevel(clip, at)
      }
    }

  @Test
  fun `an equal power fade through dips the sound out and back in along the resolved gain`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val source = MediaSource.ofPath(fixture.long.absolutePath)
      val composition =
        compositionOf {
          clip(source) { trim(Duration.ZERO..<4.seconds) }
          clip(source) {
            trim(Duration.ZERO..<4.seconds)
            transitionIn(Transition(TransitionKind.FadeThrough(ArgbColor.Black), 1.seconds))
          }
        }

      val read = readOf(composition, source)
      val (first, second) = read.clips
      val out = checkNotNull(first.transitionOut).window
      val into = checkNotNull(second.transitionIn).window

      listOf(
        first to out.start + HALF * QUARTER,
        first to out.start + HALF * THREE_QUARTERS,
        second to into.start + HALF * QUARTER,
        second to into.start + HALF * THREE_QUARTERS,
      ).forEach { (clip, at) -> read.assertLevel(clip, at) }
    }

  private suspend fun readOf(
    composition: Composition,
    source: MediaSource,
  ): Read {
    val output = File.createTempFile("filmstrip-transition-audio", ".mp4").also { it.delete() }
    fixture.exported(fixture.plannedRun(composition, spec), output)
    val clips = fixture.plannedTracks(composition, spec, listOf(source)).first().clips
    val samples = decodedAudio(output.absolutePath)
    output.delete()
    return Read(clips, samples)
  }

  private class Read(
    val clips: List<ResolvedClip>,
    val samples: FloatArray,
  ) {
    private val reference: Float =
      clips.first().let { clip ->
        val at = clip.span.start + clip.outputDuration / 2
        samples.levelAt(at) / clip.gain.gainAt(at - clip.span.start)
      }

    fun assertLevel(
      clip: ResolvedClip,
      at: Duration,
    ) {
      val expected = clip.gain.gainAt(at - clip.span.start)
      val measured = samples.levelAt(at) / reference
      withClue("at $at the sound read $measured against $expected from the resolved gain") {
        (abs(measured - expected) <= DRIFT).shouldBeTrue()
      }
    }
  }

  private companion object {
    const val DRIFT = 0.05f
    val HALF = 500.milliseconds
    const val QUARTER = 0.25
    const val THREE_QUARTERS = 0.75
  }
}
