package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.bytes.ascii
import dev.jordond.filmstrip.picture.fixtures.bytes
import dev.jordond.filmstrip.picture.fixtures.ftyp
import dev.jordond.filmstrip.picture.fixtures.heifItems
import dev.jordond.filmstrip.picture.fixtures.jxlBoxed
import dev.jordond.filmstrip.picture.fixtures.jxlCodestream
import dev.jordond.filmstrip.picture.fixtures.webpChunk
import dev.jordond.filmstrip.picture.heif.clap
import dev.jordond.filmstrip.picture.heif.ispe
import dev.jordond.filmstrip.picture.pictureStoredSizeOf
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
import kotlin.test.Test

class ImageMeasureStoredSizeTest {
  private val temporaryDirectory = createTempDirectory("filmstrip-image-stored").toFile()

  @Test
  fun `a format ImageIO cannot open measures to the size core reads from its bytes`() =
    runTest {
      val pictures =
        mapOf(
          "webp" to webpLossy(Size(200, 300)),
          "heic" to heifItems(listOf(ispe(Size(64, 48))), fileType = ftyp("heic", "mif1")),
          "avif" to heifItems(listOf(ispe(Size(80, 60)))),
          "avif clap" to heifItems(listOf(ispe(Size(1288, 720)), clap(Size(1280, 720)))),
          "jxl" to jxlBoxed(jxlCodestream(orientation = null)),
        )

      for ((name, bytes) in pictures) {
        val expected = requireNotNull(pictureStoredSizeOf(bytes)) { name }
        val inMemory = measureImage(ImageSource.ofBytes(bytes)).shouldBeInstanceOf<ImageMeasurement.Measured>()
        val file = temporaryDirectory.resolve("$name.bin".replace(' ', '-')).apply { writeBytes(bytes) }
        val onDisk = measureImage(ImageSource.ofPath(file.path)).shouldBeInstanceOf<ImageMeasurement.Measured>()

        inMemory.size shouldBe expected
        onDisk.size shouldBe expected
      }
    }

  @Test
  fun `a clean aperture crops the measured size of an avif`() =
    runTest {
      val bytes = heifItems(listOf(ispe(Size(1288, 720)), clap(Size(1280, 720))))

      val measured = measureImage(ImageSource.ofBytes(bytes)).shouldBeInstanceOf<ImageMeasurement.Measured>()

      measured.size shouldBe Size(1280, 720)
    }

  private fun webpLossy(size: Size): ByteArray {
    val chunk =
      bytes {
        webpChunk(
          "VP8 ",
          byteArrayOf(0, 0, 0, 0x9D.toByte(), 0x01, 0x2A) +
            bytes { u16(size.width, true).u16(size.height, true) },
        )
      }
    return bytes {
      ascii("RIFF").u32(4L + chunk.size, little = true).ascii("WEBP")
      raw(chunk)
    }
  }
}
