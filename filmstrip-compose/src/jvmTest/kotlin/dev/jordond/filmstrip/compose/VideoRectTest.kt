package dev.jordond.filmstrip.compose

import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.LayoutDirection
import dev.jordond.filmstrip.geometry.Size
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import androidx.compose.ui.geometry.Size as ComposeSize

class VideoRectTest {
  @Test
  fun `fit letterboxes a wide picture in a square box, centred`() {
    rect(ComposeSize(1000f, 1000f), ContentScale.Fit) shouldBe Rect(Offset(0f, 250f), ComposeSize(1000f, 500f))
  }

  @Test
  fun `crop at top start overflows to the end and keeps the origin`() {
    rect(ComposeSize(1000f, 1000f), ContentScale.Crop, Alignment.TopStart) shouldBe
      Rect(Offset.Zero, ComposeSize(2000f, 1000f))
  }

  @Test
  fun `crop centred overflows both sides equally`() {
    rect(ComposeSize(1000f, 1000f), ContentScale.Crop) shouldBe Rect(Offset(-500f, 0f), ComposeSize(2000f, 1000f))
  }

  @Test
  fun `fill width in a box taller than the picture matches the width and centres vertically`() {
    rect(ComposeSize(400f, 800f), ContentScale.FillWidth) shouldBe Rect(Offset(0f, 300f), ComposeSize(400f, 200f))
  }

  @Test
  fun `inside keeps a picture smaller than the box at its own size, where fit and crop both grow it`() {
    val available = ComposeSize(1000f, 1000f)
    val inside = rect(available, ContentScale.Inside)

    inside shouldBe Rect(Offset(400f, 450f), ComposeSize(200f, 100f))
    inside shouldNotBe rect(available, ContentScale.Fit)
    inside shouldNotBe rect(available, ContentScale.Crop)
  }

  @Test
  fun `bottom end reads end as left under rtl`() {
    val available = ComposeSize(1000f, 1000f)

    rect(available, ContentScale.Inside, Alignment.BottomEnd, LayoutDirection.Rtl).topLeft shouldBe Offset(0f, 900f)
    rect(available, ContentScale.Inside, Alignment.BottomEnd, LayoutDirection.Ltr).topLeft shouldBe Offset(800f, 900f)
  }

  @Test
  fun `fill bounds stretches to the box`() {
    rect(ComposeSize(300f, 700f), ContentScale.FillBounds) shouldBe Rect(Offset.Zero, ComposeSize(300f, 700f))
  }

  @Test
  fun `a box with no area holds no picture`() {
    rect(ComposeSize(0f, 500f), ContentScale.Fit) shouldBe Rect.Zero
    rect(ComposeSize(500f, 0f), ContentScale.Crop) shouldBe Rect.Zero
  }

  @Test
  fun `a source with no size yet fills the box`() {
    val available = ComposeSize(300f, 200f)

    videoContentRect(Size(0, 0), available, ContentScale.Crop, Alignment.Center, LayoutDirection.Ltr) shouldBe
      Rect(Offset.Zero, available)
  }

  @Test
  fun `an infinite side is measured as fit from the origin`() {
    rect(ComposeSize(400f, Float.POSITIVE_INFINITY), ContentScale.Crop) shouldBe
      Rect(Offset.Zero, ComposeSize(400f, 200f))
  }

  private fun rect(
    available: ComposeSize,
    contentScale: ContentScale,
    alignment: Alignment = Alignment.Center,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
  ): Rect = videoContentRect(SOURCE, available, contentScale, alignment, layoutDirection)

  private companion object {
    val SOURCE = Size(200, 100)
  }
}
