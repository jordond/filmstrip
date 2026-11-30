package dev.jordond.filmstrip.ffmpeg.picture

import dev.jordond.filmstrip.effects.overlay.DecodedPicture
import dev.jordond.filmstrip.effects.overlay.OverlayPictureRead
import dev.jordond.filmstrip.effects.overlay.StoredSamples
import dev.jordond.filmstrip.ffmpeg.internal.picture.FfmpegPictureDecoder
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveAtLeastSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.awt.image.BufferedImage
import java.awt.image.IndexColorModel
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * A PNG in each pixel format this ffmpeg's PNG encoder writes, decoded by [FfmpegPictureDecoder] and held against the
 * samples the JDK reads out of the same file.
 *
 * The decode hands the picture back through the PNG the child writes on its standard output, so every format a source
 * can reach that PNG in is here, the palette and one-bit ones the decode writes out as another format among them.
 */
class FfmpegPicturePngFormatsMediaTest {
  private val decoder = FfmpegPictureDecoder(hostFfmpeg)

  @Test
  fun `a PNG of every format the encoder writes decodes to the samples it stores`() {
    for (format in FORMATS) {
      val png = pattern(format)
      val read = decoder.decode(ImageSource.ofBytes(png))
      val picture =
        withClue(
          "$format $read",
        ) { read.shouldBeInstanceOf<OverlayPictureRead.Read<DecodedPicture>>() }.value
      val expected = stored(ImageIO.read(ByteArrayInputStream(png)))
      withClue(format) {
        picture.size shouldBe PATTERN
        texels(picture.samples) shouldBe expected
        expected.distinct() shouldHaveAtLeastSize 2
      }
    }
  }

  private fun texels(samples: StoredSamples): List<Int> =
    when (samples) {
      is StoredSamples.Argb -> samples.argb.toList()
      is StoredSamples.Rgba16 -> samples.rgba.map { it.toInt() and WIDE }
    }

  // The samples [image] stores, as packed ARGB at eight bits or fewer and as four sixteen-bit samples a texel past
  // that, read off its palette or its raster so the JDK converts nothing.
  private fun stored(image: BufferedImage): List<Int> {
    if (image.colorModel is IndexColorModel) {
      return image.getRGB(0, 0, image.width, image.height, null, 0, image.width).toList()
    }
    val raster = image.raster
    val bands = raster.numBands
    val deep = raster.sampleModel.getSampleSize(0) > BYTE_BITS
    val full = if (deep) WIDE else BYTE
    return (0 until image.height).flatMap { y ->
      (0 until image.width).flatMap { x ->
        val color = List(3) { raster.getSample(x, y, if (bands < 3) 0 else it) }
        val alpha = if (bands % 2 == 0) raster.getSample(x, y, bands - 1) else full
        if (deep) color + alpha else listOf((alpha shl 24) or (color[0] shl 16) or (color[1] shl 8) or color[2])
      }
    }
  }

  private fun pattern(format: String): ByteArray {
    // testsrc2 draws even sizes only, so the odd one is cut out of the next size up.
    val drawn = "testsrc2=s=${PATTERN.width + 1}x${PATTERN.height + 1}:d=1:alpha=160"
    val source = "$drawn,format=rgba,crop=${PATTERN.width}:${PATTERN.height}:0:0"
    val command =
      listOf(hostFfmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", source) +
        listOf("-frames:v", "1", "-pix_fmt", format, "-c:v", "png", "-f", "image2pipe", "-")
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val bytes = process.inputStream.readAllBytes()
    withClue("ffmpeg failed writing $format") { process.waitFor() shouldBe 0 }
    return bytes
  }

  private companion object {
    val PATTERN = Size(37, 21)
    val FORMATS =
      listOf("rgb24", "rgba", "rgb48be", "rgba64be", "gray", "gray16be", "ya8", "ya16be", "pal8", "monob")
    const val BYTE = 0xFF
    const val WIDE = 0xFFFF
    const val BYTE_BITS = 8
  }
}
