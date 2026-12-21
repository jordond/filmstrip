package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.ffmpeg.internal.ffmpegTransitionLimit
import dev.jordond.filmstrip.ffmpeg.internal.lowering.mixShape
import dev.jordond.filmstrip.test.everyTransitionKind
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class EveryTransitionKindLoweringTest : TransitionLoweringCase() {
  @Test
  fun everyKindHasNoLimitOnAnyShape() {
    for (kind in everyTransitionKind) {
      for (shape in TransitionShape.entries) {
        val ask = TransitionAsk(kind, shape, drawsPicture = true, overlapsSound = true, hdrTransfer = null)

        withClue("$kind $shape") { shouldNotThrowAny { ffmpegTransitionLimit(ask) }.shouldBeNull() }
      }
    }
  }

  @Test
  fun everyKindHasAMixShape() {
    for (kind in everyTransitionKind) {
      withClue("$kind") { shouldNotThrowAny { kind.mixShape } }
    }
  }

  @Test
  fun everyKindLowersAgainstAColour() {
    for (kind in everyTransitionKind) {
      withClue("$kind") { shouldNotThrowAny { invocationOf(gridCompositionFor(fadeThroughTrack(kind = kind))) } }
    }
  }

  @Test
  fun everyOverlappingKindLowersBetweenTwoClips() {
    for (kind in everyTransitionKind.filter { Transition(it, 1.seconds).overlap > Duration.ZERO }) {
      val track = dissolveTrack(listOf(1.seconds, 1.seconds), kinds = listOf(kind))

      withClue("$kind") { shouldNotThrowAny { invocationOf(gridCompositionFor(track)) } }
    }
  }
}
