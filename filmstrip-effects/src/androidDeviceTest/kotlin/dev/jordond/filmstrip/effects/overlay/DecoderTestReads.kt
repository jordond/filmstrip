package dev.jordond.filmstrip.effects.overlay

import android.content.Context
import android.os.Build
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.ycbcrToRgb
import kotlin.math.abs

internal const val HEIC_FIXTURE_UNDECODED =
  "Android's HEIC decoder hands back no frame for the 64 by 64 ColorPictures HEIC stills"

internal fun List<Int>.argbThrough(
  matrix: Int,
  primaries: Int,
  transfer: Int,
  fullRange: Boolean,
): Int =
  ycbcrToRgb(this[0], this[1], this[2], matrix, primaries, transfer, fullRange)
    .fold(OPAQUE) { argb, code -> (argb shl 8) or code }

internal fun List<Int>.argbThrough(
  matrix: Int,
  fullRange: Boolean,
  picture: ByteArray,
): Int {
  val coding = checkNotNull(pictureYcbcrCoding(picture)) { "core reads no YCbCr coding for this picture" }
  return argbThrough(matrix, coding.primaries, coding.transfer, fullRange)
}

internal fun channelsOff(
  read: Int,
  want: Int,
): Int = intArrayOf(16, 8, 0).maxOf { abs((read ushr it and 0xFF) - (want ushr it and 0xFF)) }

internal fun Int.hex(): String = toUInt().toString(16)

internal fun ByteArray.conversionHere(): DecoderConversion? = forAndroidDecoder(Build.VERSION.SDK_INT).conversion

internal fun ByteArray.ownConversion(fullRange: Boolean? = null): DecoderConversion? {
  val coding = checkNotNull(pictureYcbcrCoding(this)) { "core reads no YCbCr coding for this picture" }
  if (coding.refusal != null) return null
  val range = fullRange ?: coding.fullRange
  return decoderConversionOf(coding.reading, range, Build.VERSION.SDK_INT, coding.avif, coding.tenBitSamples)
}

internal val DecoderConversion?.refused: Boolean
  get() = this == null || refusal != null

internal fun ByteArray.refusalMiss(
  what: String,
  conversion: DecoderConversion?,
): String? {
  val want = conversion?.refusal ?: pictureYcbcrCoding(this)?.refusal
  val picture = ImageSource.ofBytes(this).read(context = null)
  val reason = (picture as? RefusedPicture)?.reason
  return "$what came to $picture, ${reason ?: "drawn"}, where it should be refused as: $want".takeIf { reason != want }
}

internal fun ImageSource.decode(context: Context?): DecodedPicture? = read(context) as? DecodedPicture

private const val OPAQUE = 0xFF
