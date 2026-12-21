package dev.jordond.filmstrip.sample.playground

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class TransitionSettingsTest {
  private val first = MediaSource.ofUri("file:///first.mp4")
  private val second = MediaSource.ofUri("file:///second.mp4")

  @Test
  fun `each choice builds its kind and the moving kinds carry the edge`() {
    transitionOf(TransitionSettings(choice = TransitionChoice.Dissolve)).kind shouldBe TransitionKind.Dissolve
    transitionOf(TransitionSettings(choice = TransitionChoice.FadeThrough)).kind shouldBe
      TransitionKind.FadeThrough(ArgbColor.Black)
    transitionOf(TransitionSettings(TransitionChoice.Wipe, TransitionEdge.Top))
      .kind
      .shouldBeInstanceOf<TransitionKind.Wipe>()
      .from shouldBe TransitionEdge.Top
    transitionOf(TransitionSettings(TransitionChoice.Slide, TransitionEdge.End))
      .kind
      .shouldBeInstanceOf<TransitionKind.Slide>()
      .from shouldBe TransitionEdge.End
    transitionOf(TransitionSettings(TransitionChoice.Push, TransitionEdge.Bottom))
      .kind
      .shouldBeInstanceOf<TransitionKind.Push>()
      .from shouldBe TransitionEdge.Bottom
  }

  @Test
  fun `the edit runs both clips less the transition's overlap`() {
    listOf(TransitionChoice.Dissolve, TransitionChoice.FadeThrough).forEach { choice ->
      val settings = TransitionSettings(choice = choice, duration = 1.seconds)
      transitionsEdit(first, second, settings).duration shouldBe 4.seconds + 4.seconds - transitionOf(settings).overlap
    }
  }

  @Test
  fun `the code names the kind, its edge and the duration`() {
    val settings = TransitionSettings(TransitionChoice.Slide, TransitionEdge.Bottom, 500.milliseconds)
    codeText(transitionsCode(settings)) shouldContain
      "transitionIn(TransitionKind.Slide(TransitionEdge.Bottom), 500.milliseconds)"
  }

  @Test
  fun `only the experimental kinds ask for the opt in`() {
    val fade = codeText(transitionsCode(TransitionSettings(choice = TransitionChoice.FadeThrough)))
    fade shouldContain "transitionIn(TransitionKind.FadeThrough(ArgbColor.Black), 1.seconds)"
    fade shouldNotContain "TransitionEdge"
    fade shouldNotContain "OptIn"
    val dissolve = codeText(transitionsCode(TransitionSettings(choice = TransitionChoice.Dissolve)))
    dissolve shouldContain "// Needs @OptIn(ExperimentalFilmstripApi::class)"
    dissolve shouldContain "transitionIn(TransitionKind.Dissolve, 1.seconds)"
  }

  @Test
  fun `the edge survives a kind without one`() {
    val wipe = TransitionSettings(TransitionChoice.Wipe, TransitionEdge.Top)
    val push = wipe.copy(choice = TransitionChoice.FadeThrough).copy(choice = TransitionChoice.Push)
    transitionOf(push).kind.shouldBeInstanceOf<TransitionKind.Push>().from shouldBe TransitionEdge.Top
  }

  @Test
  fun `the summary names the kind, its edge and the length`() {
    transitionSummary(TransitionSettings(TransitionChoice.Wipe, TransitionEdge.Start, 1.seconds)) shouldBe
      "WIPE · START · 1S"
    transitionSummary(TransitionSettings(TransitionChoice.Dissolve, duration = 500.milliseconds)) shouldBe
      "DISSOLVE · 500MS"
    transitionSummary(TransitionSettings(TransitionChoice.FadeThrough, duration = 2.seconds)) shouldBe
      "FADE THROUGH · 2S"
  }
}
