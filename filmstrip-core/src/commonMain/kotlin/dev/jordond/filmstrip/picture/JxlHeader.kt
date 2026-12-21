package dev.jordond.filmstrip.picture

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.malformed

internal class JxlHeader(
  val width: Int,
  val height: Int,
  val orientation: PictureOrientation,
  val hasAlpha: Boolean,
  val bitDepth: Int,
)

/**
 * How many bits a sample of the JPEG XL [bytes] stores, or null when the picture is not a JPEG XL or its header
 * cannot be read.
 *
 * A bare codestream and a boxed file both answer, and a floating point sample answers its width. A picture whose
 * header says nothing about depth is 8 bits.
 */
@InternalFilmstripApi
public fun jpegXlBitDepth(bytes: ByteArray): Int? =
  completeInPlace {
    walkPicture(ByteArrayPicture(bytes)) {
      when (val container = container()) {
        PictureContainer.JxlCodestream, PictureContainer.JxlBoxed -> {
          jxlHeaderOf(jxlCodestreamHead(container, JXL_METADATA_BYTES)).bitDepth
        }
        else -> {
          null
        }
      }
    }
  }

internal fun jxlHeaderOf(codestream: ByteView): JxlHeader {
  if (!codestream.matches(0, JXL_CODESTREAM)) malformed()
  val bits = JxlBitReader(codestream, JXL_CODESTREAM.size * 8L)
  val small = bits.read(1) == 1
  val height = bits.side(small)
  val ratio = bits.read(3)
  val width = if (ratio == 0) bits.side(small) else (height.toLong() * RATIOS[ratio] / RATIO_BASE[ratio]).toInt()
  val allDefault = bits.read(1) == 1
  val extraFields = !allDefault && bits.read(1) == 1
  val orientation = if (extraFields) PictureOrientation.ofExif(bits.read(3) + 1) else PictureOrientation.Normal
  val metadata = if (allDefault) JxlMetadata(DEFAULT_BIT_DEPTH, false) else bits.metadataOf(extraFields)
  return JxlHeader(width, height, orientation, metadata.hasAlpha, metadata.bitDepth)
}

private class JxlMetadata(
  val bitDepth: Int,
  val hasAlpha: Boolean,
)

private fun JxlBitReader.metadataOf(extraFields: Boolean): JxlMetadata {
  var depth = DEFAULT_BIT_DEPTH
  return try {
    if (extraFields) skipExtraFields()
    depth = readBitDepth()
    read(1)
    val count = u32(exactly(0), exactly(1), plus(4, 2), plus(12, 1))
    var found = false
    var index = 0
    while (!found && index < minOf(count, JXL_MAX_EXTRA_CHANNELS)) {
      found = extraChannelIsAlpha()
      index++
    }
    JxlMetadata(depth, found)
  } catch (_: MalformedPicture) {
    JxlMetadata(depth, false)
  }
}

private fun JxlBitReader.skipExtraFields() {
  if (read(1) == 1) skipSize()
  if (read(1) == 1) {
    val div8 = read(1) == 1
    val side = if (div8) arrayOf(exactly(16), exactly(32), plus(5, 1), plus(9, 33)) else PREVIEW_SIDE
    u32(*side)
    if (read(3) == 0) u32(*side)
  }
  if (read(1) == 1) {
    u32(exactly(100), exactly(1000), plus(10, 1), plus(30, 1))
    u32(exactly(1), exactly(1001), plus(8, 1), plus(10, 1))
    u32(exactly(0), plus(3, 0), plus(16, 0), plus(32, 0))
    read(1)
  }
}

private fun JxlBitReader.skipSize() {
  val small = read(1) == 1
  side(small)
  if (read(3) == 0) side(small)
}

private fun JxlBitReader.readBitDepth(): Int =
  if (read(1) == 1) {
    u32(exactly(32), exactly(16), exactly(24), plus(6, 1)).also { read(4) }
  } else {
    u32(exactly(8), exactly(10), exactly(12), plus(6, 1))
  }

private fun JxlBitReader.extraChannelIsAlpha(): Boolean {
  if (read(1) == 1) return true
  val type = u32(exactly(0), exactly(1), plus(4, 2), plus(12, 18))
  if (type == EXTRA_CHANNEL_ALPHA) return true
  readBitDepth()
  u32(exactly(0), exactly(3), exactly(4), plus(3, 1))
  val nameLength = u32(exactly(0), plus(4, 0), plus(5, 16), plus(10, 48))
  skip(nameLength * 8L)
  when (type) {
    EXTRA_CHANNEL_SPOT -> skip(SPOT_COLOUR_BITS)
    EXTRA_CHANNEL_CFA -> u32(exactly(1), plus(2, 0), plus(4, 3), plus(8, 19))
  }
  return false
}

private class Distribution(
  val bits: Int,
  val offset: Int,
)

private fun exactly(value: Int) = Distribution(0, value)

private fun plus(
  bits: Int,
  offset: Int,
) = Distribution(bits, offset)

private class JxlBitReader(
  private val view: ByteView,
  private var position: Long,
) {
  fun read(count: Int): Int {
    var value = 0
    for (bit in 0 until count) {
      val byte = view.u8((position ushr 3).toInt())
      value = value or (((byte ushr (position and 7).toInt()) and 1) shl bit)
      position++
    }
    return value
  }

  fun skip(count: Long) {
    if (position + count > view.end * 8L) malformed()
    position += count
  }

  fun u32(vararg choices: Distribution): Int {
    val choice = choices[read(2)]
    return read(choice.bits) + choice.offset
  }

  fun side(small: Boolean): Int = if (small) (read(5) + 1) * 8 else read(SIZE_BITS[read(2)]) + 1
}

private val SIZE_BITS = intArrayOf(9, 13, 18, 30)

private val RATIOS = longArrayOf(0, 1, 12, 4, 3, 16, 5, 2)
private val RATIO_BASE = longArrayOf(1, 1, 10, 3, 2, 9, 4, 1)

private val PREVIEW_SIDE = arrayOf(plus(6, 1), plus(8, 65), plus(10, 321), plus(12, 1089))

private const val DEFAULT_BIT_DEPTH = 8
private const val EXTRA_CHANNEL_ALPHA = 0
private const val EXTRA_CHANNEL_SPOT = 2
private const val EXTRA_CHANNEL_CFA = 5
private const val SPOT_COLOUR_BITS = 64L

internal const val JXL_MAX_EXTRA_CHANNELS: Int = 256

internal const val JXL_EXTRA_CHANNEL_BYTES: Int = 1088
