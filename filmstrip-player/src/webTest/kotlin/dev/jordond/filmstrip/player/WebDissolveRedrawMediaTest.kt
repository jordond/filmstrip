package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.diff
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.test.assertFramesDiffer
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class WebDissolveRedrawMediaTest {
  @Test
  fun aPausedEffectSwapInsideADissolveWindowRedrawsWithoutALoad() =
    contractTest { scope ->
      val bare = dissolved()
      val dimmed = dissolved(Brightness(DIM))
      diff(bare, dimmed) shouldBe CompositionDiff.ParametersOnly

      val subject = WebEngineUnderTest(scope)
      val engine = subject.engine
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(bare).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }
        val inside = IN_WINDOW
        engine.seekTo(inside, SeekAccuracy.Exact)
        awaitContract("the seek into the window to land") { recorder.seekCompletions.isNotEmpty() }
        recorder.lastState.isPlaying shouldBe false
        val before = engine.readback.awaitFrame(inside)
        val loads = subject.platformLoads

        engine.awaitComposition(dimmed).shouldBeInstanceOf<SetCompositionResult.Success>()
        subject.awaitQuiet()

        subject.platformLoads shouldBe loads
        val after = engine.readback.awaitFrame(inside)
        assertFramesDiffer(
          expected = before.asTestFrame(),
          actual = after.asTestFrame(),
          message = "the paused swap reached no pixel inside the window at $inside",
        )
      }
    }

  private fun dissolved(vararg effects: EffectSpec): Composition {
    val source = webFixtureComposition().clips.first().source
    val trim = TimeRange.of(Duration.ZERO, CLIP_LENGTH)
    val fade = Transition(TransitionKind.Dissolve, WINDOW)
    return Composition(
      tracks = listOf(Track(listOf(Clip(source, trim), Clip(source, trim).withTransitionIn(fade)))),
      effects = effects.toList(),
    )
  }

  private companion object {
    const val DIM = 0.4f
    val WINDOW = 300.milliseconds
    val IN_WINDOW = CLIP_LENGTH - WINDOW / 2
  }
}
