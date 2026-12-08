package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.picture.jpegXlBitDepth
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

@OptIn(InternalFilmstripApi::class)
class JxlBitDepthTest {
  private val every: List<JxlPicture> =
    listOf(
      JxlPictures.RAMP_8,
      JxlPictures.RAMP_10,
      JxlPictures.RAMP_12,
      JxlPictures.RAMP_16,
      JxlPictures.ORIENTATION_6,
      JxlPictures.ORIENTATION_5,
      JxlPictures.SRGB,
      JxlPictures.DISPLAY_P3,
      JxlPictures.ICC_TAGGED,
    )

  @Test
  fun everyPictureReportsTheDepthItWasBuiltAt() {
    for (picture in every) {
      jpegXlBitDepth(picture.bytes()) shouldBe picture.bitDepth
    }
  }

  @Test
  fun aTruncatedHeaderGivesNullAndNeverThrows() {
    val bytes = JxlPictures.RAMP_10.bytes()

    for (length in 0 until bytes.size) {
      jpegXlBitDepth(bytes.copyOf(length))
    }
    jpegXlBitDepth(bytes.copyOf(3)).shouldBeNull()
  }

  @Test
  fun aPictureThatIsNotAJpegXlGivesNull() {
    jpegXlBitDepth(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)).shouldBeNull()
  }
}
