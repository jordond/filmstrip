package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.effects.FakeDecoder
import dev.jordond.filmstrip.effects.LINEAR
import dev.jordond.filmstrip.effects.LINEAR_COLOR
import dev.jordond.filmstrip.effects.argbOf
import dev.jordond.filmstrip.effects.decodedOf
import dev.jordond.filmstrip.effects.jpegOf
import dev.jordond.filmstrip.effects.pngOf
import dev.jordond.filmstrip.effects.tagged
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.picture.pictureOrientationOf
import dev.jordond.filmstrip.picture.pictureStoredSizeOf
import dev.jordond.filmstrip.test.AnimatedApngs
import dev.jordond.filmstrip.test.AnimatedGifs
import dev.jordond.filmstrip.test.AnimatedPictures
import dev.jordond.filmstrip.test.IccPictures
import dev.jordond.filmstrip.test.OrientedPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.test.Test

class StillPictureTest {
  private val stored = OrientedPictures.SIZE

  @Test
  fun `a tagged jpeg ffmpeg opens as it is keeps its tag as the turn left to apply`() =
    runTest {
      val jpeg = jpegOf(BufferedImage(stored.width, stored.height, BufferedImage.TYPE_INT_RGB))

      for (tag in 1..8) {
        val bytes = OrientedPictures.taggedJpeg(jpeg, tag)
        val orientation = pictureOrientationOf(bytes)

        val drawn =
          stillPicture(
            ImageSource.ofBytes(bytes),
            FakeDecoder(stored),
          ).shouldBeInstanceOf<StillPicture.Drawn>()

        withClue("tag $tag") {
          drawn.orientation shouldBe orientation
          drawn.size shouldBe pictureStoredSizeOf(bytes)
          drawn.image.shouldBeInstanceOf<ImageSource.Bytes>()
        }
      }
    }

  @Test
  fun `an animated picture whose first frame is smaller than its canvas gives the composited first canvas`() =
    runTest {
      val canvas = AnimatedPictures.CANVAS
      val ops =
        listOf(
          AnimatedPictures.Op(0, 0, AnimatedPictures.Tiles.RED),
          AnimatedPictures.Op(0, 0, AnimatedPictures.Tiles.GREEN),
        )
      val first = AnimatedPictures.canvases(canvas, ops).first()

      for (bytes in listOf(AnimatedApngs.bytes(canvas, ops), AnimatedGifs.bytes(canvas, ops, loops = 0))) {
        val decoder = FakeDecoder(canvas)
        val drawn = stillPicture(ImageSource.ofBytes(bytes), decoder).shouldBeInstanceOf<StillPicture.Drawn>()

        decoder.measured.size shouldBe 0
        decoder.decodes.size shouldBe 0
        drawn.size shouldBe canvas
        drawn.orientation shouldBe PictureOrientation.Normal
        val png = ImageIO.read((drawn.image as ImageSource.Bytes).unsafeBytes().inputStream())
        for ((x, y) in listOf(4 to 3, 20 to 20)) png.getRGB(x, y) shouldBe first[y * canvas.width + x]
      }
    }

  @Test
  fun `a decoded picture is laid out by the decode and leaves nothing to turn`() =
    runTest {
      val webp = OrientedPictures.taggedWebp(lossyWebp(), 6)
      val decoder = FakeDecoder(stored, decoded = decodedOf(rgbOf(OrientedPictures.samples(), stored), null))

      val drawn = stillPicture(ImageSource.ofBytes(webp), decoder).shouldBeInstanceOf<StillPicture.Drawn>()

      drawn.orientation shouldBe PictureOrientation.Normal
      drawn.size shouldBe PictureOrientation.Rotate90.orientedSize(stored)
      drawn.orientation.rotationDegrees shouldBe 0
      decoder.decodes.size shouldBe 1
    }

  @Test
  fun `the turn the decode baked plus the turn left is the one the probe reports`() =
    runTest {
      for (tag in 1..8) {
        val png = OrientedPictures.taggedPng(OrientedPictures.png(), tag)
        val tagged = tagged(png, LINEAR)
        val decoder = FakeDecoder(stored, decoded = decodedOf(rgbOf(OrientedPictures.samples(), stored), LINEAR_COLOR))
        val probe = pictureOrientationOf(tagged)

        val drawn = stillPicture(ImageSource.ofBytes(tagged), decoder).shouldBeInstanceOf<StillPicture.Drawn>()

        withClue("tag $tag") {
          drawn.orientation shouldBe PictureOrientation.Normal
          drawn.size shouldBe probe.orientedSize(requireNotNull(pictureStoredSizeOf(tagged)))
        }
      }
    }

  @Test
  fun `a tagged picture is drawn in the sRGB codes core converts its colour to`() =
    runTest {
      val texels = OrientedPictures.samples()
      val png = tagged(OrientedPictures.png(), LINEAR)
      val color = requireNotNull(pictureColor(png))
      val decoder = FakeDecoder(stored, decoded = decodedOf(rgbOf(texels, stored), color))

      val drawn = stillPicture(ImageSource.ofBytes(png), decoder).shouldBeInstanceOf<StillPicture.Drawn>()
      val codes = pictureSrgbCodes(color, texels)
      val written = argbOf((drawn.image as ImageSource.Bytes).unsafeBytes())

      val middle = stored.width * (stored.height / 2) + stored.width / 2
      written[middle] shouldBe codes[middle]
    }

  @Test
  fun `a display p3 picture is drawn in the sRGB codes core converts its colour to`() =
    runTest {
      val png = IccPictures.DISPLAY_P3.pngOf(stored)
      val color = requireNotNull(pictureColor(png))
      val raw = IntArray(stored.width * stored.height) { IccPictures.DISPLAY_P3.texel }
      val decoder = FakeDecoder(stored, decoded = decodedOf(rgbOf(raw, stored), color))

      val drawn = stillPicture(ImageSource.ofBytes(png), decoder).shouldBeInstanceOf<StillPicture.Drawn>()
      val written = argbOf((drawn.image as ImageSource.Bytes).unsafeBytes())

      written[written.size / 2] shouldBe pictureSrgbCodes(color, raw)[raw.size / 2]
    }

  @Test
  fun `an animated gif is read through the decoder, which gives its first frame`() =
    runTest {
      val gif = "GIF89a".encodeToByteArray() + ByteArray(GIF_BODY)
      val decoder = FakeDecoder(stored, decoded = decodedOf(rgbOf(OrientedPictures.samples(), stored), null))

      val drawn = stillPicture(ImageSource.ofBytes(gif), decoder).shouldBeInstanceOf<StillPicture.Drawn>()

      decoder.decodes.size shouldBe 1
      drawn.size shouldBe stored
      drawn.image.shouldBeInstanceOf<ImageSource.Bytes>()
    }

  @Test
  fun `a picture the decoder cannot read is refused with its reason`() =
    runTest {
      val refused =
        stillPicture(
          ImageSource.ofBytes("GIF89a".encodeToByteArray() + ByteArray(GIF_BODY)),
          FakeDecoder(null, "no frame"),
        )

      refused.shouldBeInstanceOf<StillPicture.Refused>().message.contains("no frame") shouldBe true
    }

  private fun rgbOf(
    texels: IntArray,
    size: Size,
  ): BufferedImage =
    BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB).apply {
      setRGB(0, 0, size.width, size.height, texels, 0, size.width)
    }

  private fun lossyWebp(): ByteArray {
    val sides = byteArrayOf(stored.width.toByte(), 0, stored.height.toByte(), 0)
    val chunk =
      "VP8 ".encodeToByteArray() + byteArrayOf(10, 0, 0, 0) + byteArrayOf(0, 0, 0, 0x9D.toByte(), 0x01, 0x2A) + sides
    val body = "WEBP".encodeToByteArray() + chunk
    return "RIFF".encodeToByteArray() + byteArrayOf(body.size.toByte(), 0, 0, 0) + body
  }

  private companion object {
    const val GIF_BODY = 32
  }
}
