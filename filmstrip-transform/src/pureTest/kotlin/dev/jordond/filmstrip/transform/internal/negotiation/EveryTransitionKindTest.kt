package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.transitionLeadOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.test.everyTransitionKind
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import io.kotest.assertions.throwables.shouldNotThrowAny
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

  private fun video() = fixture.clip(audioRate = AUDIO_RATE)

  private companion object {
    const val AUDIO_RATE = 48_000
  }
}
