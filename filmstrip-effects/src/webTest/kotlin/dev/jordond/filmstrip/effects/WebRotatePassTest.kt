package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.frameToSource
import dev.jordond.filmstrip.effects.overlay.TEXT_ATTRIBUTES
import dev.jordond.filmstrip.effects.overlay.TEXT_CAPABILITIES
import dev.jordond.filmstrip.geometry.Size
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class WebRotatePassTest {
  @Test
  fun everyAngleTakesItsTurnedFrameMatrix() {
    for (degrees in listOf(10, 30, 45, 90, 135, 180, 270, 350, -30, 390)) {
      withClue("Rotate($degrees)") {
        matrixOf(Rotate(degrees), SIZE).toList() shouldBe Rotate(degrees).frameToSource(SIZE).toList()
      }
    }
  }

  @Test
  fun aTurnAfterACropReadsTheCroppedSize() {
    val cropped = Size(80, 100)

    val matrix = matrixOf(Rotate(30), cropped).toList()

    matrix shouldBe Rotate(30).frameToSource(cropped).toList()
    (matrix == Rotate(30).frameToSource(SIZE).toList()) shouldBe false
  }

  private fun matrixOf(
    rotate: Rotate,
    size: Size,
  ): FloatArray {
    val attributes =
      Attributes(
        inputSize = size,
        outputSize = TEXT_ATTRIBUTES.outputSize,
        layoutSize = TEXT_ATTRIBUTES.layoutSize,
        colorSpace = TEXT_ATTRIBUTES.colorSpace,
        hdrTransfer = TEXT_ATTRIBUTES.hdrTransfer,
        frameRate = TEXT_ATTRIBUTES.frameRate,
        span = TEXT_ATTRIBUTES.span,
        opaque = TEXT_ATTRIBUTES.opaque,
        previewClock = TEXT_ATTRIBUTES.previewClock,
        storedSize = TEXT_ATTRIBUTES.storedSize,
      )
    val resolved = BuiltInEffectResolver().resolve(rotate, TEXT_CAPABILITIES, attributes)
    return resolved
      .shouldBeInstanceOf<EffectResolution.Resolved>()
      .effect.pass.uniforms
      .getValue("uTexMatrix")
  }

  private companion object {
    val SIZE = Size(200, 100)
  }
}
