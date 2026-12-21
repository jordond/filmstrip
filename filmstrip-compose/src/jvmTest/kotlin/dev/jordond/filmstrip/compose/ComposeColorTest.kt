package dev.jordond.filmstrip.compose

import androidx.compose.ui.graphics.Color
import dev.jordond.filmstrip.color.ArgbColor
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class ComposeColorTest {
  @Test
  fun anOpaqueColourRoundTrips() {
    Color(0xFF1E90FF).toArgbColor().toColor() shouldBe Color(0xFF1E90FF)
  }

  @Test
  fun aHalfAlphaColourKeepsItsAlpha() {
    val color = Color(0x80308020).toArgbColor()

    color shouldBe ArgbColor(0x80308020)
    color.alpha shouldBe 0x80
  }
}
