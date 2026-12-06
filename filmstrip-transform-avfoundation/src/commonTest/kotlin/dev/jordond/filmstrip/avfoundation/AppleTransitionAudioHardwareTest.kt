package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import platform.Foundation.NSUUID
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleTransitionAudioHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }
  private val source = MediaSource.ofPath(fixture(TONE))

  @Test
  fun `a cut dissolve at the edges of a track steps the sound at the middle of its window`() =
    runTest(timeout = TIMEOUT) {
      val cut = Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.Cut)
      val composition =
        compositionOf {
          clip(source) {
            trim(Duration.ZERO..<CLIP)
            transitionIn(cut)
            transitionOut(cut)
          }
        }

      val read = readOf(composition)
      val clip = read.clips.single()
      val times = listOf(WINDOW / 4, WINDOW * 3 / 4, CLIP - WINDOW * 3 / 4, CLIP - WINDOW / 4)

      times.map { clip.gain.gainAt(it) } shouldBe listOf(0f, 1f, 1f, 0f)
      times.forEach { read.assertLevel(clip, it) }
    }

  @Test
  fun `an equal power fade through dips the sound out and back in along the resolved gain`() =
    runTest(timeout = TIMEOUT) {
      val composition =
        compositionOf {
          clip(source) { trim(Duration.ZERO..<CLIP) }
          clip(source) {
            trim(Duration.ZERO..<CLIP)
            transitionIn(Transition(TransitionKind.FadeThrough(ArgbColor.Black), WINDOW))
          }
        }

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

  private suspend fun readOf(composition: Composition): Read =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      val clips =
        when (val result = avFoundationExportEngine(components).resolve(composition, SPEC)) {
          is ResolveResult.Refused -> {
            error(result.error.message)
          }
          is ResolveResult.Resolved -> {
            result.composition.tracks
              .first()
              .clips
          }
        }
      val path = TestScratch.directory + "filmstrip-apple-transition-audio-" + NSUUID().UUIDString + ".mp4"
      filmstrip.exportOrFail(composition, SPEC, path)
      try {
        Read(clips, audioOf(path))
      } finally {
        NSFileManager.defaultManager.removeItemAtPath(path, error = null)
      }
    }

  private class Read(
    val clips: List<ResolvedClip>,
    val audio: AudioProbe,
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

    private fun amplitudeAt(at: Duration): Float = audio.toneOver(at - READ / 2, READ, TONE_HZ)
  }

  private companion object {
    val TIMEOUT = 5.minutes
    const val TONE = "apple_export_long.mp4"
    const val TONE_HZ = 440
    const val DRIFT = 0.1f
    val CLIP = 4.seconds
    val WINDOW = 1.seconds
    val READ = 60.milliseconds
    val SPEC = ExportSpec(heightPx = 180)
  }
}
