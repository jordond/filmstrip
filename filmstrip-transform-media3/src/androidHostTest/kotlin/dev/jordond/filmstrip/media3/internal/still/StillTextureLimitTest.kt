package dev.jordond.filmstrip.media3.internal.still

import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.geometry.Size
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.test.Test

class StillTextureLimitTest {
  @Test
  fun theHeapBudgetIsTwelveMillionTexelsAndEveryTargetCarriesIt() {
    ANDROID_HEAP_STILL_TEXELS shouldBe 12_000_000L
    StillTexture(8192, measured = true).target.maxTexels shouldBe ANDROID_HEAP_STILL_TEXELS
  }

  @Test
  fun theReportedClampNamesTheHeapBudgetAndTheSizes() {
    val clamp = androidStillClamp(Size(8000, 6000), Size(4000, 3000), StillTexture(8192, measured = true))

    clamp.reason shouldBe DegradationReason.ResolutionClamped
    clamp.message shouldContain "$ANDROID_HEAP_STILL_TEXELS px in all"
    clamp.message shouldContain "8000x6000 px was decoded at 4000x3000 px"
  }
}
