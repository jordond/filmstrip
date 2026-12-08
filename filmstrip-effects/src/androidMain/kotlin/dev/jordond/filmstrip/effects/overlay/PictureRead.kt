package dev.jordond.filmstrip.effects.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import androidx.core.net.toUri
import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.color.YcbcrCoding
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureContainer
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.animated.FrameSamples
import dev.jordond.filmstrip.picture.heif.ALPHA_UNREADABLE_REASON
import dev.jordond.filmstrip.picture.heif.RestatedHeif
import dev.jordond.filmstrip.picture.heif.UnturnedHeif
import dev.jordond.filmstrip.picture.heif.heifAlpha
import dev.jordond.filmstrip.picture.heif.heifCodedSizeRefusal
import dev.jordond.filmstrip.picture.heif.heifWithRestatedColor
import dev.jordond.filmstrip.picture.heif.heifWithoutOrientation
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.picture.pictureContainerOf
import dev.jordond.filmstrip.picture.pictureCropOf
import dev.jordond.filmstrip.picture.pictureOrientationOf
import dev.jordond.filmstrip.picture.pictureWithoutOrientationTag
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.picture.withColorDescriptionsHidden
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

internal sealed interface PictureRead

internal class DecodedPicture(
  val bitmap: Bitmap,
  val color: PictureColor?,
  val limits: List<DecoderLimit> = emptyList(),
  val orientation: PictureOrientation = PictureOrientation.Normal,
  val crop: PictureCrop? = null,
) : PictureRead {
  val shownSize: Size get() = orientation.orientedSize(crop?.size ?: bitmap.size())
}

internal class RefusedPicture(
  val reason: String,
) : PictureRead

internal data object UnreadablePicture : PictureRead

internal data object ContextlessPicture : PictureRead

internal fun ImageSource.read(context: Context?): PictureRead = encoded(context).read()

internal sealed interface EncodedPicture {
  class Read(
    val bytes: ByteArray,
  ) : EncodedPicture

  class Unread(
    val read: PictureRead,
  ) : EncodedPicture
}

internal fun ImageSource.encoded(
  context: Context?,
  ceiling: Long = PICTURE_PEAK_CEILING,
): EncodedPicture =
  when (val arm = this) {
    is ImageSource.Path -> {
      fileRead(arm.path, ceiling)
    }
    is ImageSource.Bytes -> {
      EncodedPicture.Read(arm.unsafeBytes())
    }
    is ImageSource.Uri -> {
      val parsed = runCatching { arm.uri.toUri() }.getOrNull()
      when {
        parsed == null -> {
          EncodedPicture.Unread(UnreadablePicture)
        }
        parsed.scheme == null || parsed.scheme == "file" -> {
          parsed.path?.let { fileRead(it, ceiling) } ?: EncodedPicture.Unread(UnreadablePicture)
        }
        context == null -> {
          EncodedPicture.Unread(ContextlessPicture)
        }
        else -> {
          streamRead(ceiling) { context.contentResolver.openInputStream(parsed) }
        }
      }
    }
  }

internal fun EncodedPicture.read(sampleSize: Int = 1): PictureRead =
  when (this) {
    is EncodedPicture.Read -> decoded(bytes, sampleSize)
    is EncodedPicture.Unread -> read
  }

private fun decoded(
  bytes: ByteArray,
  sampleSize: Int,
): PictureRead {
  val sdk = Build.VERSION.SDK_INT
  val input = bytes.forAndroidDecoder(sdk)
  input.refusal?.let { return RefusedPicture(it) }
  val prepared = input.bytes
  val options = BitmapFactory.Options().apply { inPremultiplied = false }
  val shape = options.readShape(prepared)
  options.keepWideSamples(shape, input.readOnlyIntoHalfFloats(sdk))
  val crop = pictureCropOf(bytes)
  val sampledCrop =
    crop?.let {
      requireNotNull(it.sampledBy(sampleSize)) { "$it is not a whole number of texels at $sampleSize" }
    }
  options.inSampleSize = sampleSize
  val bitmap =
    BitmapFactory.decodeByteArray(prepared, 0, prepared.size, options)
      ?: return RefusedPicture(noFrameRefusal(input.coding, sdk).message)
  val limits = decoderLimits(bytes, input, bitmap.halfFloatCurve() != null)
  if (sampledCrop != null && !sampledCrop.liesWithin(bitmap.size())) {
    return RefusedPicture(sampledCrop.refusalFor(bitmap.size()))
  }
  return DecodedPicture(bitmap, pictureColor(bytes), limits, pictureOrientationOf(bytes), sampledCrop)
}

internal fun PictureCrop.sampledBy(sample: Int): PictureCrop? =
  if (left % sample == 0 && top % sample == 0 && size.width % sample == 0 && size.height % sample == 0) {
    PictureCrop(left / sample, top / sample, Size(size.width / sample, size.height / sample))
  } else {
    null
  }

internal fun stillWebpSamples(bytes: ByteArray): FrameSamples? {
  val options = BitmapFactory.Options().apply { inPremultiplied = false }
  val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
  try {
    val width = bitmap.width
    val height = bitmap.height
    val argb = IntArray(width * height)
    bitmap.getPixels(argb, 0, width, 0, 0, width, height)
    val samples = ShortArray(argb.size * SAMPLES_PER_TEXEL)
    for ((at, texel) in argb.withIndex()) {
      samples[at * SAMPLES_PER_TEXEL] = ((texel shr RED_SHIFT and BYTE) * EIGHT_BIT_UNIT).toShort()
      samples[at * SAMPLES_PER_TEXEL + 1] = ((texel shr GREEN_SHIFT and BYTE) * EIGHT_BIT_UNIT).toShort()
      samples[at * SAMPLES_PER_TEXEL + 2] = ((texel and BYTE) * EIGHT_BIT_UNIT).toShort()
      samples[at * SAMPLES_PER_TEXEL + ALPHA] = ((texel ushr ALPHA_SHIFT) * EIGHT_BIT_UNIT).toShort()
    }
    return FrameSamples(width, height, samples, sixteenBit = false)
  } finally {
    bitmap.recycle()
  }
}

internal class DecoderInput(
  val bytes: ByteArray,
  val coding: YcbcrCoding?,
  val conversion: DecoderConversion?,
  val refusal: String? = conversion?.refusal,
)

internal fun DecoderInput.readOnlyIntoHalfFloats(sdk: Int): Boolean {
  val matrix = conversion?.matrix ?: return false
  return coding?.avif == true && avifReadsOnlyIntoHalfFloats(matrix, sdk)
}

internal fun ByteArray.forAndroidDecoder(sdk: Int): DecoderInput {
  val coding = pictureYcbcrCoding(this)
  val unreadAlpha = heifAlpha(this)?.refusal?.takeIf { it == ALPHA_UNREADABLE_REASON }
  val unseen = heifCodedSizeRefusal(this) ?: unreadAlpha ?: refusalBeforeDecoder(coding, sdk)
  unseen?.let { return DecoderInput(this, coding, conversion = null, refusal = it) }
  val described = withColorDescriptionsHidden(keepNclxPrimaries = true)
  var handedFullRange: Boolean? = null
  val rewrite: RestatedHeif =
    if (coding == null) {
      when (val unturned = heifWithoutOrientation(described)) {
        is UnturnedHeif.Refused -> unturned
        is UnturnedHeif.Handed -> RestatedHeif.Unrestated(unturned.bytes)
      }
    } else {
      heifWithRestatedColor(described) { _, fullRange, _ ->
        handedFullRange = fullRange
        checkNotNull(restatedForDecoder(coding.reading, fullRange, sdk, coding.avif, coding.tenBitSamples))
      }
    }
  val handed =
    when (rewrite) {
      is UnturnedHeif.Refused -> return DecoderInput(this, coding, conversion = null, refusal = rewrite.message)
      is RestatedHeif.Restated -> rewrite.bytes
      is RestatedHeif.Unrestated -> rewrite.bytes
    }
  val unrestated = rewrite is RestatedHeif.Unrestated
  val conversion = coding?.decoderConversionOf(sdk, handedFullRange, restated = !unrestated)
  val refusal =
    conversion?.refusal ?: coding?.takeIf { unrestated && conversion == null }?.unrestatedRefusal(sdk, handedFullRange)
  return DecoderInput(pictureWithoutOrientationTag(handed.withColorDescriptionsHidden()), coding, conversion, refusal)
}

private class PictureShape(
  val packedTenBit: Boolean,
  val halfFloat: Boolean,
)

private fun BitmapFactory.Options.readShape(picture: ByteArray): PictureShape {
  inJustDecodeBounds = true
  BitmapFactory.decodeByteArray(picture, 0, picture.size, this)
  inJustDecodeBounds = false
  val sdk = Build.VERSION.SDK_INT
  return PictureShape(
    packedTenBit = sdk >= Build.VERSION_CODES.TIRAMISU && outConfig == Bitmap.Config.RGBA_1010102,
    halfFloat = outConfig == Bitmap.Config.RGBA_F16,
  )
}

private fun BitmapFactory.Options.keepWideSamples(
  shape: PictureShape,
  matrixNeedsHalfFloats: Boolean,
) {
  if (shape.halfFloat || shape.packedTenBit || matrixNeedsHalfFloats) preferHalfFloats()
}

internal const val PREFERRED_EXTENDED_SRGB_API = Build.VERSION_CODES.Q

internal fun BitmapFactory.Options.preferHalfFloats() {
  inPreferredConfig = Bitmap.Config.RGBA_F16
  if (Build.VERSION.SDK_INT >= PREFERRED_EXTENDED_SRGB_API) {
    inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB)
  }
}

internal fun decoderLimits(
  picture: ByteArray,
  input: DecoderInput,
  halfFloat: Boolean,
): List<DecoderLimit> =
  listOfNotNull(
    DecoderLimit.EightBitCut.takeIf { !halfFloat && picture.isSixteenBitPng() },
  ) + input.conversion?.limits.orEmpty() +
    listOfNotNull(DecoderLimit.AvifTwelveBitCut.takeIf { !halfFloat && input.coding?.twelveBitAvif == true })

private fun ByteArray.isSixteenBitPng(): Boolean =
  size > PNG_BIT_DEPTH &&
    pictureContainerOf(this) == PictureContainer.Png &&
    String(this, PNG_IHDR_TYPE, 4, Charsets.ISO_8859_1) == "IHDR" &&
    this[PNG_BIT_DEPTH].toInt() == SIXTEEN_BITS

private fun ImageSource.fileRead(
  path: String,
  ceiling: Long,
): EncodedPicture {
  val file = File(path)
  if (runCatching { file.length() > ceiling }.getOrDefault(false)) return tooLarge(ceiling)
  return streamRead(ceiling) { file.inputStream() }
}

private inline fun ImageSource.streamRead(
  ceiling: Long,
  open: () -> InputStream?,
): EncodedPicture =
  runCatching {
    val stream = open() ?: return EncodedPicture.Unread(UnreadablePicture)
    stream.use { it.readWithin(ceiling) }?.let(EncodedPicture::Read) ?: tooLarge(ceiling)
  }.getOrDefault(EncodedPicture.Unread(UnreadablePicture))

private fun ImageSource.tooLarge(ceiling: Long): EncodedPicture =
  EncodedPicture.Unread(RefusedPicture(pictureTooLargeToRead(this, ceiling)))

internal fun InputStream.readWithin(ceiling: Long): ByteArray? {
  val held = ByteArrayOutputStream()
  val chunk = ByteArray(READ_CHUNK)
  var total = 0L
  while (true) {
    val read = read(chunk)
    if (read < 0) return held.toByteArray()
    total += read
    if (total > ceiling) return null
    held.write(chunk, 0, read)
  }
}

private const val READ_CHUNK = 64 * 1024

private const val SAMPLES_PER_TEXEL = 4
private const val ALPHA = 3
private const val ALPHA_SHIFT = 24
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val BYTE = 0xFF
private const val EIGHT_BIT_UNIT = 257

private const val PNG_IHDR_TYPE = 12
private const val PNG_BIT_DEPTH = 24
private const val SIXTEEN_BITS = 16
