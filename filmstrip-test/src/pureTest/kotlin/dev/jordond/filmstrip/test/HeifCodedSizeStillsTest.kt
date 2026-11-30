package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.heif.HeifGridRead
import dev.jordond.filmstrip.picture.heif.HeifOverlayRead
import dev.jordond.filmstrip.picture.heif.heifCodedSizeRefusal
import dev.jordond.filmstrip.picture.heif.heifPrimaryGrid
import dev.jordond.filmstrip.picture.heif.heifPrimaryOverlay
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

/**
 * Core's compare of the size each coded item declares with the size its data holds, on the stills [HeifStills] and
 * [HeifOverlays] write around real codestreams.
 */
class HeifCodedSizeStillsTest {
  private val avif = ColorPictures.NCLX_UNSPECIFIED.thumbnail()
  private val heic = ColorPictures.HEICS.first().thumbnail()

  @Test
  fun `no stock still or grid is refused`() {
    for (picture in ColorPictures.AVIFS + ColorPictures.HEICS_WITH_SIGNAL_VARIANTS) {
      withClue("$picture") { heifCodedSizeRefusal(picture.bytes()).shouldBeNull() }
      withClue("$picture grid") { heifCodedSizeRefusal(picture.gridBytes()).shouldBeNull() }
      withClue("$picture thumbnail") { heifCodedSizeRefusal(picture.bytes(avif)).shouldBeNull() }
    }
  }

  @Test
  fun `no stock still with an alpha item or overlay is refused`() {
    heifCodedSizeRefusal(still(avif, AlphaPlanes.avif())).shouldBeNull()
    heifCodedSizeRefusal(still(heic, AlphaPlanes.heic())).shouldBeNull()
    heifCodedSizeRefusal(grid(List(4) { AlphaPlanes.avifTile(it) })).shouldBeNull()
    heifCodedSizeRefusal(overlay(alpha = AlphaPlanes.avif())).shouldBeNull()
  }

  @Test
  fun `a still declaring a larger or a smaller size than its codestream is refused`() {
    for (item in listOf(avif, heic)) {
      val held = "${item.size.width}x${item.size.height}"
      for (declared in listOf(Size(item.size.width * 2, item.size.height * 2), Size(4, 4))) {
        val reason = heifCodedSizeRefusal(still(sized(item, declared))).shouldNotBeNull()
        reason shouldContain "coded image 1 is declared as ${declared.width}x${declared.height} "
        reason shouldContain "holds $held,"
      }
    }
  }

  @Test
  fun `a still one sample off in either direction is refused`() {
    for (declared in listOf(Size(9, 8), Size(8, 7))) {
      heifCodedSizeRefusal(still(sized(avif, declared))).shouldNotBeNull() shouldContain
        "declared as ${declared.width}x${declared.height} "
    }
  }

  @Test
  fun `an alpha item declaring another size than its codestream is refused`() {
    for ((item, plane) in listOf(avif to AlphaPlanes.avif(), heic to AlphaPlanes.heic())) {
      val lying = HeifAlphaPlane(plane.itemType, plane.configuration, plane.codestream, Size(16, 4))
      heifCodedSizeRefusal(still(item, lying)).shouldNotBeNull() shouldContain "coded image 2 is declared as 16x4 "
    }
  }

  @Test
  fun `an input of an overlay and of its alpha is refused by its own size`() {
    val images = listOf(avif, sized(avif, Size(8, 6)))
    heifCodedSizeRefusal(overlay(images = images)).shouldNotBeNull() shouldContain "is declared as 8x6 "
    val plane = AlphaPlanes.avif()
    val lying = HeifAlphaPlane(plane.itemType, plane.configuration, plane.codestream, Size(6, 8))
    heifCodedSizeRefusal(overlay(alpha = lying)).shouldNotBeNull() shouldContain "is declared as 6x8 "
  }

  @Test
  fun `a grid or an overlay core refuses for its layout is left to that refusal`() {
    val large = sized(avif, Size(16384, 16384))
    val tooLarge = HeifOverlays.overlay("avif", avif, listOf(0 to 0), Size(8, 8), images = listOf(large))
    heifPrimaryOverlay(tooLarge).shouldBeInstanceOf<HeifOverlayRead.Refused>()
    heifCodedSizeRefusal(tooLarge).shouldBeNull()
    val grid = HeifStills.grid("avif", avif.itemType, avif.configuration, avif.codestream, large.size)
    heifPrimaryGrid(grid).shouldBeInstanceOf<HeifGridRead.Refused>()
    heifCodedSizeRefusal(grid).shouldBeNull()
    val alpha =
      HeifOverlays.overlay(
        "avif",
        avif,
        listOf(0 to 0),
        Size(8, 8),
        alpha = AlphaPlanes.avif(),
        nested = setOf(0),
      )
    heifCodedSizeRefusal(alpha).shouldBeNull()
  }

  @Test
  fun `a cropped and a turned still are compared ahead of the crop and the turn`() {
    val plain = ColorPictures.NCLX_UNSPECIFIED.bytes()
    val cropped = OrientedPictures.heifWithProperties(plain, listOf(OrientedPictures.cleanAperture(4, 6)))
    heifCodedSizeRefusal(cropped).shouldBeNull()
    heifCodedSizeRefusal(OrientedPictures.taggedHeif(plain, 1, null)).shouldBeNull()
    heifCodedSizeRefusal(OrientedPictures.taggedHeif(cropped, 3, 0)).shouldBeNull()
    val lying =
      OrientedPictures.heifWithProperties(
        still(sized(avif, Size(8, 4))),
        listOf(OrientedPictures.quarterTurn(1)),
      )
    heifCodedSizeRefusal(lying).shouldNotBeNull()
  }

  private fun sized(
    item: HeifThumbnail,
    size: Size,
  ) = HeifThumbnail(item.itemType, item.configuration, item.codestream, size)

  private fun still(
    item: HeifThumbnail,
    alpha: HeifAlphaPlane? = null,
  ): ByteArray {
    val brand = if (item.itemType == "av01") "avif" else "heic"
    return HeifStills.still(brand, item.itemType, item.configuration, item.codestream, item.size, alpha = alpha)
  }

  private fun grid(alpha: List<HeifAlphaPlane>): ByteArray =
    HeifStills.grid("avif", avif.itemType, avif.configuration, avif.codestream, avif.size, alpha = alpha)

  private fun overlay(
    images: List<HeifThumbnail> = listOf(avif, avif),
    alpha: HeifAlphaPlane? = null,
  ): ByteArray =
    HeifOverlays.overlay("avif", avif, listOf(0 to 0, 6 to 3), Size(16, 12), images = images, alpha = alpha)
}
