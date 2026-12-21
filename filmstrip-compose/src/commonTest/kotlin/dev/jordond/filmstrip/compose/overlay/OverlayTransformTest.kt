package dev.jordond.filmstrip.compose.overlay

import dev.jordond.filmstrip.geometry.Anchor
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class OverlayTransformTest {
  @Test
  fun eachCopyKeepsTheFieldsItDoesNotName() {
    val start = OverlayTransform(Anchor(0.25f, 0.75f), scale = 1.5f, rotationDegrees = 30f)

    start.withCenter(Anchor.Center) shouldBe OverlayTransform(Anchor.Center, 1.5f, 30f)
    start.withScale(2f) shouldBe OverlayTransform(Anchor(0.25f, 0.75f), 2f, 30f)
    start.withRotationDegrees(-45f) shouldBe OverlayTransform(Anchor(0.25f, 0.75f), 1.5f, -45f)
  }
}
