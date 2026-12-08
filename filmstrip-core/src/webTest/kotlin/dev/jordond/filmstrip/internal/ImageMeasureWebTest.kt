@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.URL
import dev.jordond.filmstrip.media.blobOf
import dev.jordond.filmstrip.media.probe.IMAGE_PROBE_SIZE
import dev.jordond.filmstrip.media.probe.MIRRORED_IMAGE_PROBE_ORIENTATION
import dev.jordond.filmstrip.media.probe.imageProbeBytes
import dev.jordond.filmstrip.media.probe.rotatedImageProbeBytes
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.test.Test

@OptIn(ExperimentalEncodingApi::class)
class ImageMeasureWebTest {
  @Test
  fun aBitmapInMemoryMeasuresToItsBoundsUnderTheTypeReadOffItsBytes() =
    runTest {
      val measured =
        measureImage(
          ImageSource.ofBytes(imageProbeBytes()),
        ).shouldBeInstanceOf<ImageMeasurement.Measured>()

      measured.size shouldBe IMAGE_PROBE_SIZE
      measured.exifOrientation shouldBe EXIF_ORIENTATION_NORMAL
      measured.format shouldBe "bmp"
    }

  @Test
  fun anObjectUrlReadsTheSameStoredBoundsAndTagAsItsBytes() =
    runTest {
      val bytes = rotatedImageProbeBytes(MIRRORED_IMAGE_PROBE_ORIENTATION, bigEndian = false)
      val url = URL.createObjectURL(blobOf(bytes, "image/jpeg"))

      try {
        val byUrl = measureImage(ImageSource.ofUri(url)).shouldBeInstanceOf<ImageMeasurement.Measured>()
        val inMemory = measureImage(ImageSource.ofBytes(bytes)).shouldBeInstanceOf<ImageMeasurement.Measured>()

        byUrl.size shouldBe IMAGE_PROBE_SIZE
        byUrl.exifOrientation shouldBe MIRRORED_IMAGE_PROBE_ORIENTATION
        byUrl.format shouldBe "jpeg"
        byUrl.size shouldBe inMemory.size
        byUrl.exifOrientation shouldBe inMemory.exifOrientation
      } finally {
        URL.revokeObjectURL(url)
      }
    }

  @Test
  fun aHalfAlphaAvifReadsAsAlphaFromBytesAndFromAnObjectUrl() =
    runTest {
      val bytes = Base64.decode(AVIF_FROM_AVIFENC_LOSSLESS_OF_A_4X4_HALF_ALPHA_PNG)
      val url = URL.createObjectURL(blobOf(bytes, "image/avif"))

      try {
        val inMemory = measureImage(ImageSource.ofBytes(bytes)).shouldBeInstanceOf<ImageMeasurement.Measured>()
        val byUrl = measureImage(ImageSource.ofUri(url)).shouldBeInstanceOf<ImageMeasurement.Measured>()

        inMemory.hasAlpha shouldBe true
        byUrl.hasAlpha shouldBe true
      } finally {
        URL.revokeObjectURL(url)
      }
    }

  @Test
  fun aPathOrBytesNoBrowserDecodesAreUnreadable() =
    runTest {
      measureImage(ImageSource.ofPath("/photos/beach.jpg")).shouldBeInstanceOf<ImageMeasurement.Unreadable>()
      measureImage(ImageSource.ofBytes(ByteArray(64) { it.toByte() })).shouldBeInstanceOf<ImageMeasurement.Unreadable>()
    }
}

private const val AVIF_FROM_AVIFENC_LOSSLESS_OF_A_4X4_HALF_ALPHA_PNG =
  "AAAAIGZ0eXBhdmlmAAAAAGF2aWZtaWYxbWlhZk1BMUEAAAGGbWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAcGljdAAAAAAAAAAAAAAAAAAAAAAOcGl0bQAAAAAAAQAAACxpbG9jAAAAAEQAAAIAAQAAAAEAAAG8AAAAIQACAAAAAQAAAa4AAAAOAAAAQmlpbmYAAAAAAAIAAAAaaW5mZQIAAAAAAQAAYXYwMUNvbG9yAAAAABppbmZlAgAAAAACAABhdjAxQWxwaGEAAAAAGmlyZWYAAAAAAAAADmF1eGwAAgABAAEAAADDaXBycAAAAJ1pcGNvAAAAFGlzcGUAAAAAAAAABAAAAAQAAAAQcGl4aQAAAAADCAgIAAAADGF2MUOBIAAAAAAAE2NvbHJuY2x4AAEAAgAAgAAAAA5waXhpAAAAAAEIAAAADGF2MUOBABwAAAAAOGF1eEMAAAAAdXJuOm1wZWc6bXBlZ0I6Y2ljcDpzeXN0ZW1zOmF1eGlsaWFyeTphbHBoYQAAAAAeaXBtYQAAAAAAAAACAAEEAQKDBAACBAEFhgcAAAA3bWRhdBIACgUYBH2FQDIDEAAMEgAKCDgEfYQECAJAMhMQAAAAD/o+zI8Meo/EScp7MklQ"
