package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.test.OrientedPictures
import io.kotest.matchers.booleans.shouldBeTrue
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal enum class StillFormat(
  val imageIoName: String,
) {
  Png("png"),
  Jpeg("jpg"),
}

internal object StillPictures {
  const val BLOCK = 16
  val SIZE = Size(OrientedPictures.SIZE.width * BLOCK, OrientedPictures.SIZE.height * BLOCK)

  fun source(
    bytes: ByteArray,
    length: Duration = 2.seconds,
  ): MediaSource.Image = MediaSource.Image(ImageSource.ofBytes(bytes), length)

  fun quadrants(
    format: StillFormat,
    orientation: PictureOrientation?,
  ): ByteArray {
    val image = BufferedImage(SIZE.width, SIZE.height, BufferedImage.TYPE_INT_RGB)
    val texels = OrientedPictures.samples()
    for (y in 0 until SIZE.height) {
      for (x in 0 until SIZE.width) image.setRGB(x, y, texels[y / BLOCK * OrientedPictures.SIZE.width + x / BLOCK])
    }
    val encoded =
      ByteArrayOutputStream().also { ImageIO.write(image, format.imageIoName, it).shouldBeTrue() }.toByteArray()
    return when {
      orientation == null -> encoded
      format == StillFormat.Png -> OrientedPictures.taggedPng(encoded, orientation.exif)
      else -> OrientedPictures.taggedJpeg(encoded, orientation.exif)
    }
  }

  fun flat(
    color: ArgbColor,
    size: Size,
  ): ByteArray = pngOf(color.argb, size)

  fun quadrantMiddles(shown: Size): List<Pair<Int, Int>> {
    val xs = listOf(shown.width / 4, shown.width * 3 / 4)
    val ys = listOf(shown.height / 4, shown.height * 3 / 4)
    return ys.flatMap { y -> xs.map { x -> x to y } }
  }
}
