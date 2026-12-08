package dev.jordond.filmstrip.picture

import dev.jordond.filmstrip.geometry.Size
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class PictureOrientationTurnTest {
  @Test
  fun everyEntryIsBuiltFromItsTurnAndMirror() {
    for (orientation in PictureOrientation.entries) {
      PictureOrientation.of(orientation.rotationDegrees, orientation.mirrored) shouldBe orientation
    }
  }

  @Test
  fun aTurnThenAMirrorReadsTheSameTexelsAsTheEntry() {
    val stored = Size(6, 4)
    for (orientation in PictureOrientation.entries) {
      val shown = orientation.orientedSize(stored)
      val turned = PictureOrientation.of(orientation.rotationDegrees, mirrored = false)
      for (y in 0 until shown.height) {
        for (x in 0 until shown.width) {
          val mirroredX = if (orientation.mirrored) shown.width - 1 - x else x

          turned.sourceOf(mirroredX, y, shown) shouldBe orientation.sourceOf(x, y, shown)
        }
      }
    }
  }
}
