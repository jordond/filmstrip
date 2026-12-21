package dev.jordond.filmstrip.media3.internal.still

import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import io.kotest.matchers.collections.shouldContainExactly
import kotlin.test.Test

class StillLimitsTest {
  @Test
  fun aLimitWithTheSameMessageIsKeptAndAnnouncedOnce() {
    val announced = mutableListOf<Degradation>()
    val limits = StillLimits { announced += it }

    limits.report(CLAMP)
    limits.report(Degradation(DegradationReason.ResolutionClamped, CLAMP.message))
    limits.report(OTHER)

    limits.reported() shouldContainExactly listOf(CLAMP, OTHER)
    announced shouldContainExactly listOf(CLAMP, OTHER)
  }

  @Test
  fun aResetLimitIsAnnouncedAgainTheNextTimeItIsReported() {
    val announced = mutableListOf<Degradation>()
    val limits = StillLimits { announced += it }

    limits.report(CLAMP)
    limits.reset()
    limits.reported() shouldContainExactly emptyList()
    limits.report(CLAMP)

    announced shouldContainExactly listOf(CLAMP, CLAMP)
  }

  private companion object {
    val CLAMP = Degradation(DegradationReason.ResolutionClamped, "first")
    val OTHER = Degradation(DegradationReason.ResolutionClamped, "second")
  }
}
