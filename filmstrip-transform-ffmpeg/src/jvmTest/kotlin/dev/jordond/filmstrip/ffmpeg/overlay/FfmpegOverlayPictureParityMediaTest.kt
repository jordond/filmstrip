package dev.jordond.filmstrip.ffmpeg.overlay

import dev.jordond.filmstrip.color.SIXTEEN_BIT_MAX
import dev.jordond.filmstrip.color.pictureLight
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayPictureDecoder
import dev.jordond.filmstrip.effects.overlay.OverlayPictureRead
import dev.jordond.filmstrip.ffmpeg.internal.picture.FfmpegPictureDecoder
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.CAPABILITIES
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.attributes
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.pictureColor
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.awt.Transparency
import java.awt.color.ICC_Profile
import java.awt.image.BufferedImage
import java.awt.image.ComponentColorModel
import java.awt.image.DataBuffer
import java.awt.image.Raster
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.plugins.tiff.BaselineTIFFTagSet
import javax.imageio.plugins.tiff.TIFFDirectory
import javax.imageio.plugins.tiff.TIFFField
import javax.imageio.plugins.tiff.TIFFTag
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds
import java.awt.color.ColorSpace as AwtColorSpace

class FfmpegOverlayPictureParityMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `a PNG tagged with a linear ICC profile lands where its profile's light puts it`() {
    val png = taggedLinear(eightBitPng())
    val light = pictureLight(pictureColor(png), opaque(TEXELS))
    assertLight(png, light, "linear ICC PNG")

    if (!fixture.available()) return
    val read = decoder.decode(ImageSource.ofBytes(png))
    val decoded =
      withClue("this ffmpeg decoded nothing from the PNG") {
        (read as? OverlayPictureRead.Read)?.value.shouldNotBeNull()
      }
    withClue("this ffmpeg's decode lost the profile") { pictureLight(decoded.color, opaque(TEXELS)) shouldBe light }
  }

  @Test
  fun `a TIFF tagged with a linear ICC profile lands where its profile's light puts it`() {
    val tiff = taggedLinearTiff()
    assertLight(tiff, pictureLight(pictureColor(tiff), opaque(TEXELS)), "linear ICC TIFF")
  }

  @Test
  fun `a sixteen bit PNG lands at the depth it stores`() {
    val samples = SIXTEEN_BIT_SAMPLES
    val light = pictureLight(null, ShortArray(samples.size) { samples[it].toShort() })
    assertLight(sixteenBitPng(), light, "sixteen bit PNG", samples.filterIndexed { at, _ -> at % CHANNELS == 3 })
  }

  @Test
  fun `a grey PNG lands where the same grey stored as RGB does`() {
    val texels = GREY_LEVELS.map { OPAQUE or (it shl RED_SHIFT) or (it shl GREEN_SHIFT) or it }.toIntArray()
    assertLight(greyPng(), pictureLight(null, texels), "grey PNG", texels.map { SIXTEEN_BIT_MAX })
  }

  private fun assertLight(
    picture: ByteArray,
    light: FloatArray,
    what: String,
    alphas: List<Int> = TEXELS.map { (it ushr ALPHA_SHIFT) * SIXTEEN_BIT_MAX / BYTE_MAX },
  ) {
    val readers = if (fixture.available()) listOf(null, decoder) else listOf(null)
    for (reader in readers) {
      val by = if (reader == null) "the JDK" else "this ffmpeg"
      for (transfer in HdrTransfer.entries) {
        val graded = mappedRaster(picture, transfer, reader)
        withClue("$what read by $by is ${graded.width} wide on the grade") { graded.width shouldBe alphas.size }
        alphas.indices.forEach { x ->
          val signal = transfer.signalFromNits(light.copyOfRange(x * CHANNELS, x * CHANNELS + 3))
          val expected = signal.map { (it.coerceIn(0f, 1f) * SIXTEEN_BIT_MAX).roundToInt() } + alphas[x]
          val read = graded.getPixel(x, 0, IntArray(CHANNELS)).toList()
          withClue("$transfer $what read by $by texel $x") { read shouldBe expected }
        }
      }
    }
  }

  private fun opaque(texels: IntArray): IntArray = texels.map { it or OPAQUE }.toIntArray()

  private fun mappedRaster(
    png: ByteArray,
    transfer: HdrTransfer,
    reader: OverlayPictureDecoder? = decoder,
  ): Raster {
    val spec = ImageOverlay(ImageSource.ofBytes(png), Corner.TopStart)
    val resolver = reader?.let(::BuiltInEffectResolver) ?: BuiltInEffectResolver()
    val resolved = resolver.resolve(spec, CAPABILITIES, attributes(transfer, 2.seconds))
    val mapped =
      (
        (resolved as EffectResolution.Resolved)
          .effect.fragment.auxInputs
          .first()
          .image as ImageSource.Bytes
      ).toByteArray()
    return ImageIO.read(ByteArrayInputStream(mapped)).raster
  }

  private companion object {
    val decoder = FfmpegPictureDecoder(hostFfmpeg)

    const val CHANNELS = 4
    const val ALPHA_SHIFT = 24
    const val RED_SHIFT = 16
    const val GREEN_SHIFT = 8
    const val BYTE_MAX = 0xFF
    const val OPAQUE = 0xFF shl 24
  }
}

private val TEXELS =
  intArrayOf(0xFFFFFFFF.toInt(), 0xFF808080.toInt(), 0xFF40A040.toInt(), 0xFF1E90FF.toInt(), 0x80FF8020.toInt())

private fun eightBitPng(): ByteArray {
  val image = BufferedImage(TEXELS.size, 1, BufferedImage.TYPE_INT_ARGB)
  image.setRGB(0, 0, TEXELS.size, 1, TEXELS, 0, TEXELS.size)
  return pngOf(image)
}

private val SIXTEEN_BIT_SAMPLES =
  intArrayOf(
    65_535,
    65_535,
    65_535,
    65_535,
    32_896,
    32_896,
    32_896,
    65_535,
    12_345,
    40_000,
    23_456,
    65_535,
    7_777,
    37_000,
    65_535,
    65_535,
    65_535,
    33_000,
    8_000,
    32_896,
  )

private fun sixteenBitPng(): ByteArray {
  val samples = SIXTEEN_BIT_SAMPLES
  val raster = Raster.createInterleavedRaster(DataBuffer.TYPE_USHORT, samples.size / 4, 1, 4, null)
  raster.setPixels(0, 0, samples.size / 4, 1, samples)
  val model =
    ComponentColorModel(
      AwtColorSpace.getInstance(AwtColorSpace.CS_sRGB),
      true,
      false,
      Transparency.TRANSLUCENT,
      DataBuffer.TYPE_USHORT,
    )
  return pngOf(BufferedImage(model, raster, false, null))
}

private val GREY_LEVELS = intArrayOf(0, 64, 128, 192, 230, 255)

private fun greyPng(): ByteArray {
  val levels = GREY_LEVELS
  val image = BufferedImage(levels.size, 1, BufferedImage.TYPE_BYTE_GRAY)
  image.raster.setPixels(0, 0, levels.size, 1, levels)
  return pngOf(image)
}

private val LINEAR_PROFILE: ByteArray = ICC_Profile.getInstance(AwtColorSpace.CS_LINEAR_RGB).data

private fun taggedLinear(png: ByteArray): ByteArray {
  val compressed = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(LINEAR_PROFILE) } }
  val body = "linear".encodeToByteArray() + byteArrayOf(0, 0) + compressed.toByteArray()
  val headerEnd = PNG_SIGNATURE + CHUNK_FRAME + IHDR_LENGTH
  return png.copyOfRange(0, headerEnd) + chunk("iCCP", body) + png.copyOfRange(headerEnd, png.size)
}

private fun taggedLinearTiff(): ByteArray {
  val image = BufferedImage(TEXELS.size, 1, BufferedImage.TYPE_INT_ARGB)
  image.setRGB(0, 0, TEXELS.size, 1, TEXELS, 0, TEXELS.size)
  val writer = ImageIO.getImageWritersByFormatName("tiff").next()
  val param = writer.defaultWriteParam
  val directory =
    TIFFDirectory.createFromMetadata(
      writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), param),
    )
  val tag = BaselineTIFFTagSet.getInstance().getTag(BaselineTIFFTagSet.TAG_ICC_PROFILE)
  directory.addTIFFField(TIFFField(tag, TIFFTag.TIFF_UNDEFINED, LINEAR_PROFILE.size, LINEAR_PROFILE))
  val out = ByteArrayOutputStream()
  ImageIO.createImageOutputStream(out).use { stream ->
    writer.output = stream
    writer.write(null, IIOImage(image, null, directory.asMetadata), param)
  }
  writer.dispose()
  return out.toByteArray()
}

private fun chunk(
  type: String,
  body: ByteArray,
): ByteArray {
  val name = type.encodeToByteArray()
  val crc = CRC32().apply { update(name) }.apply { update(body) }
  return ByteArrayOutputStream()
    .also { out ->
      DataOutputStream(out).apply {
        writeInt(body.size)
        write(name)
        write(body)
        writeInt(crc.value.toInt())
      }
    }.toByteArray()
}

private fun pngOf(image: BufferedImage): ByteArray =
  ByteArrayOutputStream().also { check(ImageIO.write(image, "png", it)) }.toByteArray()

private const val PNG_SIGNATURE = 8

private const val CHUNK_FRAME = 12
private const val IHDR_LENGTH = 13
