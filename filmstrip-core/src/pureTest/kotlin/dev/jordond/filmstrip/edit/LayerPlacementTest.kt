package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.geometry.NormalizedRect
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class LayerPlacementTest {
  private val rect = NormalizedRect(0.1f, 0.2f, 0.6f, 0.7f)

  @Test
  fun aRectOutsideTheFrameOrWithNoAreaThrows() {
    listOf(
      NormalizedRect(0.5f, 0.2f, 0.5f, 0.7f),
      NormalizedRect(0.6f, 0.2f, 0.1f, 0.7f),
      NormalizedRect(-0.1f, 0.2f, 0.6f, 0.7f),
      NormalizedRect(0.1f, 0.2f, 1.1f, 0.7f),
    ).forEach { assertFailsWith<IllegalArgumentException> { LayerPlacement(it) } }
  }

  @Test
  fun anOpacityOutsideZeroToOneThrows() {
    listOf(-0.1f, 1.1f, Float.NaN).forEach { assertFailsWith<IllegalArgumentException> { LayerPlacement(rect, it) } }
  }

  @Test
  fun aHalfOpacityInsideTheFrameBuilds() {
    val placement = LayerPlacement(rect, 0.5f)

    placement.rect shouldBe rect
    placement.opacity shouldBe 0.5f
    LayerPlacement(rect).opacity shouldBe 1f
  }

  @Test
  fun eachWitherChangesOnlyItsOwnProperty() {
    val placement = LayerPlacement(rect, 0.5f)
    val moved = NormalizedRect(0f, 0f, 0.5f, 0.5f)

    placement.withRect(moved) shouldBe LayerPlacement(moved, 0.5f)
    placement.withOpacity(0.25f) shouldBe LayerPlacement(rect, 0.25f)
    assertFailsWith<IllegalArgumentException> { placement.withOpacity(2f) }
  }

  @Test
  fun theTrackBuilderPlacesALayer() {
    val edit =
      compositionOf {
        solid(ArgbColor(0xFF336699), 1.seconds)
        track(TrackContent.Video) { placement(rect, 0.5f) }
        track(TrackContent.Video) { placement(LayerPlacement(rect)) }
      }

    edit.tracks[0].placement shouldBe null
    edit.tracks[1].placement shouldBe LayerPlacement(rect, 0.5f)
    edit.tracks[2].placement shouldBe LayerPlacement(rect)
  }
}
