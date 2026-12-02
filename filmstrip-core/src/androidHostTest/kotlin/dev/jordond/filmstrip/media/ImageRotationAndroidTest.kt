package dev.jordond.filmstrip.media

import android.media.ExifInterface
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class ImageRotationAndroidTest {
  @Test
  fun `the four turning orientations map to the turns android names them after`() {
    imageRotationOf(ExifInterface.ORIENTATION_NORMAL) shouldBe 0
    imageRotationOf(ExifInterface.ORIENTATION_ROTATE_90) shouldBe 90
    imageRotationOf(ExifInterface.ORIENTATION_ROTATE_180) shouldBe 180
    imageRotationOf(ExifInterface.ORIENTATION_ROTATE_270) shouldBe 270
  }

  @Test
  fun `the four mirrored orientations map to the turn they mirror`() {
    imageRotationOf(ExifInterface.ORIENTATION_FLIP_HORIZONTAL) shouldBe 0
    imageRotationOf(ExifInterface.ORIENTATION_FLIP_VERTICAL) shouldBe 180
    imageRotationOf(ExifInterface.ORIENTATION_TRANSPOSE) shouldBe 90
    imageRotationOf(ExifInterface.ORIENTATION_TRANSVERSE) shouldBe 270
  }

  @Test
  fun `an undefined tag reads as no rotation`() {
    imageRotationOf(ExifInterface.ORIENTATION_UNDEFINED) shouldBe 0
  }

  @Test
  fun `the fallback the measurement uses is the one android calls normal`() {
    EXIF_ORIENTATION_NORMAL shouldBe ExifInterface.ORIENTATION_NORMAL
  }
}
