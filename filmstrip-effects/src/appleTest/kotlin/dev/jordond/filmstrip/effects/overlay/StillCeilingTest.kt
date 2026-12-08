package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.test.OrientedPictures
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class StillCeilingTest {
  @Test
  fun aStillWhoseHdrDrawPassesTheCeilingIsRefusedByName() {
    val held =
      OrientedPictures
        .png()
        .nsData()
        .overlayCodes()
        .shouldBeInstanceOf<PictureRead.Read<HeldCodes>>()
        .value
    val size = OrientedPictures.SIZE
    val pixels = PictureRead.Read(OverlayPixels(held, ceiling = CEILING))

    val still = pixels.asStill(ColorSpace.Bt2020, HdrTransfer.Pq)

    still.shouldBeInstanceOf<StillImage.Refused>().message shouldBe
      tooLargeToDraw(size.width.toLong(), size.height.toLong(), CEILING)
  }

  @Test
  fun aStillWithinTheCeilingIsDrawn() {
    val held =
      OrientedPictures
        .png()
        .nsData()
        .overlayCodes()
        .shouldBeInstanceOf<PictureRead.Read<HeldCodes>>()
        .value

    val still = PictureRead.Read(OverlayPixels(held)).asStill(ColorSpace.Bt2020, HdrTransfer.Pq)

    still.shouldBeInstanceOf<StillImage.Upright>()
  }

  private companion object {
    const val CEILING = 1L
  }
}
