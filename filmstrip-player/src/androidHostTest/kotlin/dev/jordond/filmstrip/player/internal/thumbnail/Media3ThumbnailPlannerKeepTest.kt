package dev.jordond.filmstrip.player.internal.thumbnail

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.preview.Media3ReadbackPlan
import dev.jordond.filmstrip.player.internal.PlanResult
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test

class Media3ThumbnailPlannerKeepTest {
  @Test
  fun `a plan that read every window is kept`() {
    keepsPlan(PlanResult.Ready(planReading(everyWindow = true))) shouldBe true
  }

  @Test
  fun `a plan that left a window unread is lowered again`() {
    keepsPlan(PlanResult.Ready(planReading(everyWindow = false))) shouldBe false
  }

  @Test
  fun `a refusal is lowered again`() {
    keepsPlan(PlanResult.Refused(FilmstripError.Underlying(null, "refused"))) shouldBe false
    keepsPlan(PlanResult.Refused(LOWERING_TIMED_OUT)) shouldBe false
  }

  private fun planReading(everyWindow: Boolean): Media3ReadbackPlan {
    val bounds = mockk<Media3ClipReads> { every { readsEveryWindow } returns everyWindow }
    return Media3ReadbackPlan(mockk(), bounds, mockk())
  }
}
