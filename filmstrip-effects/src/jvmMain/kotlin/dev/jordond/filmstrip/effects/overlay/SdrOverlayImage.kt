package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.filePathOf
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureContainer
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.croppedSamples
import dev.jordond.filmstrip.picture.jpegProfileIsRgbOrGrey
import dev.jordond.filmstrip.picture.jpegWithoutProfile
import dev.jordond.filmstrip.picture.orientedSamples
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.picture.pictureContainerOf
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO

internal sealed interface SdrOverlayImage {
  class Drawn(
    val image: ImageSource,
    val size: Size? = null,
    val limits: List<Degradation> = emptyList(),
    val orientation: PictureOrientation = PictureOrientation.Normal,
  ) : SdrOverlayImage

  class Refused(
    val message: String,
  ) : SdrOverlayImage

  class Expired(
    val timedOut: FilmstripError.TimedOut,
  ) : SdrOverlayImage
}

internal fun storedPicture(
  image: ImageSource,
  decoder: OverlayPictureDecoder?,
  bytes: ByteArray? = image.encodedBytes(),
): StoredRead = storedPicture(image, bytes, bytes?.let(::pictureColor), decoder)

internal fun sdrOverlayImage(
  image: ImageSource,
  decoder: OverlayPictureDecoder?,
  bytes: ByteArray? = image.encodedBytes(),
): SdrOverlayImage {
  val container = bytes?.let(::pictureContainerOf)
  val heif = container == PictureContainer.Heif
  if (heif && decoder == null) return SdrOverlayImage.Refused(UNREAD_HEIF)
  val described = bytes?.let(::pictureColor)
  val codestream = container == PictureContainer.JxlCodestream || container == PictureContainer.JxlBoxed
  val opensAsBytes = bytes != null && probedByContent(bytes, container)
  val unprobed = bytes != null && !opensAsBytes
  if (unprobed && decoder == null) return SdrOverlayImage.Refused(unprobedWithoutDecoder(image))
  val lossyWebp = decoder != null && bytes != null && isLossyWebp(bytes)
  val decoded =
    decoder != null && (codestream || heif || unprobed || lossyWebp || (bytes == null && image.toolchainOnly))
  val orientation = orientationLeftOf(bytes)
  val opened = if (image is ImageSource.Bytes) image else bytes?.let(ImageSource::ofOwnedBytes) ?: image
  if (described == null && !decoded) {
    val stored = if (bytes == null) null else oneFrameOf(image, bytes, opened, decoder) { return it }
    val shown = if (bytes == null || stored == null) null else shownOf(bytes, stored)
    return SdrOverlayImage.Drawn(opened, shown, orientation = orientation)
  }

  val picture =
    when (val read = storedPicture(image, bytes, described, decoder)) {
      is StoredRead.Read -> {
        read.picture
      }
      is StoredRead.Undecoded -> {
        val refusal =
          when {
            bytes == null -> UNDECODED_UNREADABLE_IMAGE
            codestream -> UNDECODED_JPEG_XL
            heif && described == null -> UNDECODED_HEIF
            described == null -> UNDECODED_UNPROBED
            else -> UNDECODED_TAGGED_IMAGE
          }
        return SdrOverlayImage.Refused(refusal.saying(read.reason))
      }
      is StoredRead.Expired -> {
        return SdrOverlayImage.Expired(read.timedOut)
      }
      is StoredRead.Undrawn -> {
        return SdrOverlayImage.Refused(read.reason)
      }
      StoredRead.Unread -> {
        return SdrOverlayImage.Refused(UNREAD_TAGGED_IMAGE)
      }
      StoredRead.Unseen -> {
        return SdrOverlayImage.Refused(UNSEEN_COLOR)
      }
    }
  val codes = picture.samples.srgbCodes(picture.color)
  val asStored = codes.contentEquals(picture.samples.srgbCodes(null))
  if (bytes != null && !heif && !lossyWebp && asStored && opensAsBytes) {
    return SdrOverlayImage.Drawn(opened, picture.size, picture.limits, orientation)
  }
  val deep = (picture.samples as? StoredSamples.Rgba16)?.takeIf { asStored }
  val png = deep?.let { rgba16Png(it.rgba, picture.size) } ?: argbPng(codes, picture.size)
  return SdrOverlayImage.Drawn(ImageSource.ofOwnedBytes(png), picture.size, picture.limits)
}

private fun storedPicture(
  image: ImageSource,
  bytes: ByteArray?,
  described: PictureColor?,
  decoder: OverlayPictureDecoder?,
): StoredRead {
  if (decoder == null) {
    val read = bytes?.let(::readWithJdk)?.stored(described) ?: return StoredRead.Unread
    return read.laidOut(bytes)
  }

  return when (val read = decodedOnce(image, bytes, decoder)) {
    is OverlayPictureRead.Read -> {
      val decoded = read.value
      if (bytes == null && decoded.color != null) return StoredRead.Unseen
      val codestream = decoded.color.takeIf { bytes != null && isJpegXl(bytes) }
      val picture = StoredPicture(decoded.samples, decoded.size, described ?: codestream, decoded.limits)
      picture.laidOut(bytes)
    }
    is OverlayPictureRead.Refused -> {
      StoredRead.Undecoded(read.reason)
    }
    is OverlayPictureRead.Expired -> {
      StoredRead.Expired(read.timedOut())
    }
    is OverlayPictureDecode.Undrawn -> {
      StoredRead.Undrawn(read.reason)
    }
  }
}

private fun decodedOnce(
  image: ImageSource,
  bytes: ByteArray?,
  decoder: OverlayPictureDecoder,
): OverlayPictureDecode<DecodedPicture> {
  if (bytes == null) return decoder.decode(image)
  if (image is ImageSource.Bytes) return decoder.decode(image)
  val container = pictureContainerOf(bytes)
  if (probedByContent(bytes, container) || container == PictureContainer.Heif) {
    return decoder.decode(ImageSource.ofOwnedBytes(bytes))
  }
  val copy =
    try {
      File.createTempFile(COPY_PREFIX, image.extensionOf())
    } catch (unwritable: IOException) {
      return OverlayPictureRead.Refused(unwritable.message.orEmpty())
    }
  return try {
    copy.writeBytes(bytes)
    decoder.decode(ImageSource.ofPath(copy.path))
  } catch (unwritable: IOException) {
    OverlayPictureRead.Refused(unwritable.message.orEmpty())
  } finally {
    copy.delete()
  }
}

private inline fun oneFrameOf(
  image: ImageSource,
  bytes: ByteArray,
  opened: ImageSource,
  decoder: OverlayPictureDecoder?,
  refuse: (SdrOverlayImage) -> Nothing,
): Size? {
  if (decoder == null) {
    if (readWithJdk(bytes) == null) refuse(SdrOverlayImage.Refused(unreadByJdk(image)))
    return null
  }
  return when (val read = decoder.measure(opened)) {
    is OverlayPictureRead.Read -> read.value
    is OverlayPictureRead.Refused -> refuse(SdrOverlayImage.Refused(noFrame(image).saying(read.reason)))
    is OverlayPictureRead.Expired -> refuse(SdrOverlayImage.Expired(read.timedOut()))
  }
}

private fun ImageSource.extensionOf(): String {
  val path =
    when (val arm = this) {
      is ImageSource.Path -> arm.path
      is ImageSource.Uri -> filePathOf(arm.uri).orEmpty()
      is ImageSource.Bytes -> ""
    }
  val extension = File(path).extension
  return if (extension.isNotEmpty() && extension.all(Char::isLetterOrDigit)) ".$extension" else ""
}

internal fun String.saying(reason: String?): String =
  if (reason.isNullOrBlank()) this else "$this The toolchain said: ${reason.trim()}"

internal fun ImageSource.encodedBytes(): ByteArray? = encodedRead().bytes

internal fun ImageSource.encodedRead(ceiling: Long = PICTURE_PEAK_CEILING): HeldBytes {
  val path =
    when (val arm = this) {
      is ImageSource.Path -> arm.path
      is ImageSource.Uri -> filePathOf(arm.uri)
      is ImageSource.Bytes -> return HeldBytes(arm.unsafeBytes())
    }
  val tooLarge = HeldBytes(null, pictureTooLargeToRead(this, ceiling))
  return try {
    val file = path?.let(::File)?.takeIf { it.isFile } ?: return HeldBytes(null)
    if (file.length() > ceiling) return tooLarge
    val bytes = file.inputStream().use { it.readNBytes(ceiling.toInt() + 1) }
    if (bytes.size > ceiling) tooLarge else HeldBytes(bytes)
  } catch (unreadable: IOException) {
    HeldBytes(null)
  } catch (forbidden: SecurityException) {
    HeldBytes(null)
  } catch (outOfMemory: OutOfMemoryError) {
    HeldBytes(null)
  }
}

private fun probedByContent(
  bytes: ByteArray,
  container: PictureContainer?,
): Boolean =
  when (container) {
    PictureContainer.Jpeg,
    PictureContainer.Png,
    PictureContainer.Webp,
    PictureContainer.Tiff,
    PictureContainer.JxlCodestream,
    PictureContainer.JxlBoxed,
    -> true
    else -> CONTENT_PROBED.any(bytes::startsWith) || isProbedPnm(bytes)
  }

private fun ByteArray.startsWith(signature: ByteArray): Boolean =
  size >= signature.size && signature.indices.all { this[it] == signature[it] }

private fun isProbedPnm(bytes: ByteArray): Boolean {
  if (bytes.size <= PNM_FIRST_FIELD || bytes[0] != 'P'.code.toByte()) return false
  val first = bytes[PNM_FIRST_FIELD].toInt().toChar()
  return bytes[1].toInt().toChar() in '1'..'6' && bytes[2] == '\n'.code.toByte() && (first == '#' || first.isDigit())
}

private val ImageSource.toolchainOnly: Boolean
  get() = this is ImageSource.Uri && filePathOf(uri) == null

private fun readWithJdk(bytes: ByteArray): BufferedImage? =
  try {
    val readable = if (jpegProfileIsRgbOrGrey(bytes)) jpegWithoutProfile(bytes) else bytes
    ImageIO.read(ByteArrayInputStream(readable))
  } catch (unreadable: IOException) {
    null
  } catch (malformed: IllegalArgumentException) {
    null
  }

private fun BufferedImage.stored(color: PictureColor?): StoredPicture {
  val size = Size(width, height)
  return storedSamples()?.let { StoredPicture(it, size, color) }
    ?: StoredPicture(StoredSamples.Argb(getRGB(0, 0, width, height, null, 0, width)), size, null)
}

private const val COPY_PREFIX = "filmstrip-overlay-copy"
private const val PNM_FIRST_FIELD = 3

private val CONTENT_PROBED: List<ByteArray> =
  listOf(
    "BM".encodeToByteArray(),
    "qoif".encodeToByteArray(),
    byteArrayOf(0, 0, 0, 0x0C, 0x6A, 0x50, 0x20, 0x20),
    byteArrayOf(0xFF.toByte(), 0x4F, 0xFF.toByte(), 0x51),
    byteArrayOf(0x76, 0x2F, 0x31, 0x01),
    "#?RADIANCE".encodeToByteArray(),
    "SDPX".encodeToByteArray(),
    "XPDS".encodeToByteArray(),
    byteArrayOf(0x01, 0xDA.toByte()),
    byteArrayOf(0x59, 0xA6.toByte(), 0x6A, 0x95.toByte()),
    "#define".encodeToByteArray(),
  )

private fun unprobedWithoutDecoder(image: ImageSource): String =
  "The overlay image ${image.describe()} could not be drawn. This backend's graph opens a picture's bytes from a " +
    "scratch file, which takes a format ffmpeg recognises from those bytes and can repeat, and this is not one. " +
    "This catalogue was built without a picture decoder to draw it from a decode. Build the catalogue with the " +
    "backend's picture decoder, or use a format the graph repeats, such as PNG."

private fun noFrame(image: ImageSource): String =
  "The overlay image ${image.describe()} could not be decoded. This backend draws a picture by repeating its first " +
    "frame, and this ffmpeg could not decode one. Check that the file is whole and that it is a picture this ffmpeg " +
    "build decodes."

private fun unreadByJdk(image: ImageSource): String =
  "The overlay image ${image.describe()} could not be decoded. This backend draws a picture by repeating its first " +
    "frame, and the JDK could not decode one. This catalogue was built without a picture decoder, so it draws only " +
    "what the JDK reads. Check that the file is whole, or build the catalogue with the backend's picture decoder."

private const val UNDECODED_UNPROBED =
  "The overlay image could not be read. This backend draws a picture ffmpeg cannot recognise from its bytes alone " +
    "from its own decode of the picture, and this ffmpeg could not decode it. Check that the bytes are a picture " +
    "this ffmpeg build decodes."

private const val UNDECODED_TAGGED_IMAGE =
  "The overlay image could not be read. It describes its color, so this backend decodes the picture to draw its " +
    "colors the way the description defines them, and this ffmpeg could not decode it. Check that the bytes are a " +
    "picture this ffmpeg build decodes."

private const val UNDECODED_JPEG_XL =
  "The overlay image could not be read. A JPEG XL keeps its color description inside its codestream, so this " +
    "backend decodes the picture to find it, and this ffmpeg could not decode it. Check that this ffmpeg build " +
    "decodes JPEG XL."

private const val UNDECODED_HEIF =
  "The overlay image could not be read. This backend draws an AVIF or HEIC from its own decode of the picture, " +
    "since its graph cannot repeat one as it is, and this ffmpeg could not decode it. Check that this ffmpeg build " +
    "decodes AVIF and HEIC."

private const val UNDECODED_UNREADABLE_IMAGE =
  "The overlay image could not be read. This process cannot read the picture's bytes, so this backend decodes it " +
    "to draw it, and this ffmpeg could not decode it either. Check that the path or URL is readable by this " +
    "process, and that the bytes are a picture this ffmpeg build decodes."

private const val UNREAD_HEIF =
  "The overlay image could not be read. This backend draws an AVIF or HEIC from a decode of the picture, since its " +
    "graph cannot repeat one as it is, and this catalogue was built without a picture decoder. Build the catalogue " +
    "with the backend's picture decoder, or use a format the graph repeats, such as PNG."

internal const val UNSEEN_COLOR =
  "The overlay image could not be drawn in its color. This process cannot read the picture's bytes, so the color " +
    "description its container carries is out of reach, and the decode carried one that may not be the " +
    "container's. Use a path or a file URL this process can read."

private const val UNREAD_TAGGED_IMAGE =
  "The overlay image could not be read. It describes its color, so the picture is decoded to draw its colors " +
    "the way the description defines them, and the JDK could not decode it. This catalogue was built without a " +
    "picture decoder, so it draws a color-tagged picture only when the JDK reads it. Use a format the JDK reads, " +
    "such as PNG or JPEG, or build the catalogue with the backend's picture decoder."
