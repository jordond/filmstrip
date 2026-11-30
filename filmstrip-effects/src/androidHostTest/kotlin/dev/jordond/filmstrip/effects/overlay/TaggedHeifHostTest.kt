package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.heif.ALPHA_UNREADABLE_REASON
import dev.jordond.filmstrip.picture.heif.RestatedColor
import dev.jordond.filmstrip.picture.heif.RestatedHeif
import dev.jordond.filmstrip.picture.heif.UnturnedHeif
import dev.jordond.filmstrip.picture.heif.heifCodedSizeRefusal
import dev.jordond.filmstrip.picture.heif.heifWithRestatedColor
import dev.jordond.filmstrip.picture.heif.heifWithoutOrientation
import dev.jordond.filmstrip.picture.pictureOrientationOf
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.picture.withColorDescriptionsHidden
import dev.jordond.filmstrip.test.AlphaPlanes
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.HeifStills
import dev.jordond.filmstrip.test.MisdeclaredHeifs
import dev.jordond.filmstrip.test.OrientedPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

/**
 * Hands HEICs with an `irot` on their primary item to Android's decoder, checking the decoder never gets one it would
 * turn, whether or not core restates the codestream.
 */
class TaggedHeifHostTest {
  private val tagged = OrientedPictures.taggedHeif(heicRecording(BT709, false), quarterTurns = 1, mirrorAxis = null)

  @Test
  fun aTaggedPictureWhoseDropIsRefusedIsRefusedByNameOnBothRoutes() {
    val uncoded = tagged.renamed("hvc1", "hvcX").renamed("colr", "colX")
    pictureYcbcrCoding(tagged).shouldNotBeNull()
    pictureYcbcrCoding(uncoded).shouldBeNull()
    for (picture in listOf(tagged, uncoded)) {
      val sequence = picture + byteArrayOf(0, 0, 0, BOX_HEADER) + "moov".encodeToByteArray()
      val refused = heifWithoutOrientation(sequence).shouldBeInstanceOf<UnturnedHeif.Refused>()

      sequence.forAndroidDecoder(LATEST_API).refusal shouldBe refused.message
    }
  }

  @Test
  fun aTaggedPictureCoreCannotRestateStillLosesItsIrot() {
    val unread = tagged.renamed("hvcC", "hvcX")
    val described = unread.withColorDescriptionsHidden(keepNclxPrimaries = true)
    val unrestated = heifWithRestatedColor(described) { _, _, _ -> RestatedColor(BT601, BT709) }
    pictureOrientationOf(unrestated.shouldBeInstanceOf<RestatedHeif.Unrestated>().bytes) shouldBe
      PictureOrientation.Normal
    pictureOrientationOf(unread) shouldNotBe PictureOrientation.Normal

    val input = unread.forAndroidDecoder(LATEST_API)

    input.refusal.shouldBeNull()
    pictureOrientationOf(input.bytes) shouldBe PictureOrientation.Normal
  }

  // A copy with the first run of type's bytes written as replacement.
  private fun ByteArray.renamed(
    type: String,
    replacement: String,
  ): ByteArray =
    copyOf().also {
      val at = String(this, Charsets.ISO_8859_1).indexOf(type)
      replacement.encodeToByteArray().copyInto(it, at)
    }

  @Test
  fun `a coded item holding another size than it declares is refused before the decoder sees it`() {
    val lying =
      mapOf(
        "larger" to MisdeclaredHeifs.avif(Size(16, 16)),
        "smaller" to MisdeclaredHeifs.heic(Size(32, 48)),
        "tiles" to MisdeclaredHeifs.avifGrid(Size(16, 16)),
        "alpha" to MisdeclaredHeifs.avifAlpha(Size(16, 8)),
      )
    for ((name, bytes) in lying) {
      val reason = heifCodedSizeRefusal(bytes).shouldNotBeNull()
      for (sdk in listOf(30, LATEST_API)) {
        withClue("$name on API $sdk") { bytes.forAndroidDecoder(sdk).refusal shouldBe reason }
      }
    }
    MisdeclaredHeifs
      .avifAlpha(Size(8, 8))
      .forAndroidDecoder(LATEST_API)
      .refusal
      .shouldBeNull()
  }

  @Test
  fun `an alpha item whose codestream does not read is refused before the decoder sees it`() {
    val avif = ColorPictures.NCLX_UNSPECIFIED.thumbnail()
    val heic = ColorPictures.HEIC_NCLX_BT709_FULL.thumbnail()
    val stills =
      listOf(
        Triple(avif, AlphaPlanes.unreadableAvif(), ALPHA_UNREADABLE_REASON),
        Triple(heic, AlphaPlanes.unreadableHeic(), ALPHA_UNREADABLE_REASON),
        Triple(avif, AlphaPlanes.avif(), null),
        Triple(heic, AlphaPlanes.heic(), null),
      )
    for ((item, alpha, reason) in stills) {
      val brand = if (item.itemType == "av01") "avif" else "heic"
      val bytes = HeifStills.still(brand, item.itemType, item.configuration, item.codestream, item.size, alpha = alpha)
      for (sdk in listOf(30, LATEST_API)) {
        withClue("$brand on API $sdk") { bytes.forAndroidDecoder(sdk).refusal shouldBe reason }
      }
    }
  }

  private companion object {
    const val BT709 = 1
    const val BT601 = 6
    const val LATEST_API = 36
    const val BOX_HEADER: Byte = 8
  }
}
