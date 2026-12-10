package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.transitionLeadOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.test.everyTransitionKind
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class EveryTransitionKindTest {
  private val fixture = PlannerFixture()

  @Test
  fun everyKindHasALeadAndAnOverlap() {
    for (kind in everyTransitionKind) {
      val transition = Transition(kind, 1.seconds)

      withClue("$kind") {
        shouldNotThrowAny {
          transitionLeadOf(transition)
          transition.overlap
        }
      }
    }
  }

  @Test
  fun everyKindPlansBetweenTwoClips() {
    for (kind in everyTransitionKind) {
      val edit = composition(video(), video().withTransitionIn(Transition(kind, 1.seconds)))
      val ask = Ask(ExportSpec(), fixture.device(), fixture.infos(edit), undecodable = emptyMap())

      withClue("$kind") {
        val tracks =
          shouldNotThrowAny { fixture.planner().negotiate(edit, ask) }
            .composition
            .shouldNotBeNull()
            .tracks
        val streams = Streams(keepVideo = true, keepAudio = true)

        shouldNotThrowAny { transitionAsksOf(tracks, edit, streams, ask, null) } shouldHaveSize 1
      }
    }
  }

  @Test
  fun everyKindAnswersALayerEdgeOrErrorsAsDesigned() {
    for (kind in everyTransitionKind) {
      val layered =
        kind == TransitionKind.Dissolve || kind is TransitionKind.Wipe ||
          kind is TransitionKind.Slide || kind is TransitionKind.Push

      for (sense in LayerEdgeSense.entries) {
        withClue("$kind $sense") {
          if (layered) {
            shouldNotThrowAny { layerEdgeWeightOf(0.5, kind, sense, THIRD) }
          } else {
            shouldThrowAny { layerEdgeWeightOf(0.5, kind, sense, THIRD) }
            shouldThrowAny { layerEdgeSpanOf(kind, TransitionEdge.Start, sense, THIRD, 90) }
          }
        }
      }
    }
  }

  private fun video() = fixture.clip(audioRate = AUDIO_RATE)

  private companion object {
    const val AUDIO_RATE = 48_000
    const val THIRD = 1.0 / 3.0
  }
}
