package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.NearestMatrix
import dev.jordond.filmstrip.color.YcbcrCoding
import dev.jordond.filmstrip.color.YcbcrReading
import dev.jordond.filmstrip.color.nearestReadable
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.picture.heif.RestatedColor

internal class DecoderConversion(
  val matrix: Int,
  val fullRange: Boolean,
  val limits: List<DecoderLimit>,
  val refusal: String? = null,
)

internal fun readableMatrices(
  fullRange: Boolean,
  sdk: Int,
  avif: Boolean,
  tenBit: Boolean,
): Set<Int> =
  buildSet {
    add(BT601)
    val bt709LimitedFrom = if (avif && tenBit) TEN_BIT_BT709_LIMITED_API else BT709_LIMITED_API
    if (sdk >= bt709LimitedFrom || (fullRange && sdk >= WIDE_MATRIX_API)) add(BT709)
    if (sdk >= WIDE_MATRIX_API) add(BT2020)
    if (avif && sdk >= AVIF_MORE_MATRICES_API) {
      addAll(AVIF_MORE_MATRICES)
      if (fullRange && !tenBit) add(YCGCO)
    }
  }

internal fun avifReadsOnlyIntoHalfFloats(
  matrix: Int,
  sdk: Int,
): Boolean = sdk >= AVIF_HALF_FLOAT_MATRICES_API && (matrix in AVIF_MORE_MATRICES || matrix == YCGCO)

internal fun restatedForDecoder(
  reading: YcbcrReading,
  fullRange: Boolean,
  sdk: Int,
  avif: Boolean,
  tenBit: Boolean,
): RestatedColor? {
  val readable = readableMatrices(fullRange, sdk, avif, tenBit)
  val landedFullRange = decoderFullRange(fullRange, sdk, avif)
  val nearest = reading.nearestReadable(readable, fullRange, landedFullRange) ?: return null
  return RestatedColor(nearest.matrix, pairedPrimaries(nearest.matrix), landedFullRange, nclx = true)
}

internal fun decoderFullRange(
  fullRange: Boolean,
  sdk: Int,
  avif: Boolean,
): Boolean = fullRange && sdk >= if (avif) WIDE_MATRIX_API else HEIC_FULL_RANGE_API

internal fun decoderConversionOf(
  reading: YcbcrReading,
  fullRange: Boolean,
  sdk: Int,
  avif: Boolean,
  tenBit: Boolean,
): DecoderConversion? {
  val readable = readableMatrices(fullRange, sdk, avif, tenBit)
  val landedFullRange = decoderFullRange(fullRange, sdk, avif)
  val nearest = reading.nearestReadable(readable, fullRange, landedFullRange) ?: return null
  val ownMatrix = reading.nearestReadable(readable)?.takeIf { it.exact }?.matrix == nearest.matrix
  val limits =
    listOfNotNull(
      DecoderLimit.LandedThrough(avif, nearest).takeUnless { ownMatrix },
      (if (avif) DecoderLimit.AvifBeforeApi33 else DecoderLimit.HeicBeforeApi29).takeIf {
        fullRange != landedFullRange
      },
    )
  val refusal = pastBound(avif, nearest).takeUnless { nearest.withinBound }
  return DecoderConversion(nearest.matrix, landedFullRange, limits, refusal)
}

internal fun pastBound(
  avif: Boolean,
  nearest: NearestMatrix,
): String =
  "${decoderName(avif)} on this API level does not read this picture's matrix, and the nearest one it reads, " +
    "matrix ${nearest.matrix}, would turn its YCbCr samples into RGB with ${nearest.figures}."

internal fun YcbcrCoding.decoderConversionOf(
  sdk: Int,
  handedFullRange: Boolean?,
  restated: Boolean,
): DecoderConversion? {
  if (codec != CodecKind.Av1 && codec != CodecKind.Hevc) return null
  if (restated) return handedFullRange?.let { decoderConversionOf(reading, it, sdk, avif, tenBitSamples) }
  val stated = codestream ?: return null
  val statedMatrix = stated.matrix ?: return null
  val statedFullRange = stated.fullRange ?: return null
  val nclxAgrees = !fromNclx || (matrix == statedMatrix && fullRange == statedFullRange)
  val ownFullRange = handedFullRange ?: statedFullRange.takeIf { nclxAgrees } ?: return null
  val conversion = decoderConversionOf(reading, ownFullRange, sdk, avif, tenBitSamples) ?: return null
  val readsAs = if (statedMatrix in BT601_MATRICES) BT601 else statedMatrix
  val asStated =
    readsAs == conversion.matrix && ownFullRange == statedFullRange && stated.primaries == pairedPrimaries(statedMatrix)
  return conversion.takeIf { asStated }
}

internal fun YcbcrCoding.unrestatedRefusal(
  sdk: Int,
  handedFullRange: Boolean?,
): String? {
  if (codec != CodecKind.Av1 && codec != CodecKind.Hevc) return null
  return decoderConversionOf(reading, handedFullRange ?: fullRange, sdk, avif, tenBitSamples)?.refusal
}

internal val YcbcrCoding.tenBitSamples: Boolean
  get() = bitDepth == TEN_BITS

internal val YcbcrCoding.avif: Boolean
  get() = codec == CodecKind.Av1

internal val YcbcrCoding.tenBitAvif: Boolean
  get() = avif && tenBitSamples

internal val YcbcrCoding.twelveBitAvif: Boolean
  get() = avif && bitDepth == TWELVE_BITS

internal val YcbcrCoding.twelveBitHeic: Boolean
  get() = codec == CodecKind.Hevc && bitDepth == TWELVE_BITS

internal fun refusalBeforeDecoder(
  coding: YcbcrCoding?,
  sdk: Int,
): String? =
  when {
    coding == null -> null
    coding.refusal != null -> coding.refusal
    coding.twelveBitAvif && sdk >= AVIF_API && sdk != TWELVE_BIT_AVIF_API -> DecoderRefusal.AvifTwelveBit.message
    else -> null
  }

internal fun noFrameRefusal(
  coding: YcbcrCoding?,
  sdk: Int,
): DecoderRefusal =
  when {
    coding?.tenBitAvif == true && sdk == WIDE_MATRIX_API -> DecoderRefusal.AvifTenBitNoFrame
    coding?.twelveBitHeic == true && sdk >= HEIC_API -> DecoderRefusal.HeicTwelveBitNoFrame
    else -> DecoderRefusal.NoFrame
  }

internal fun pairedPrimaries(matrix: Int): Int =
  when (matrix) {
    BT709, BT2020 -> matrix
    else -> BT601
  }

private const val BT709 = 1
private const val BT601 = 6
private const val YCGCO = 8
private const val BT2020 = 9
private const val TEN_BITS = 10
private const val TWELVE_BITS = 12
private val BT601_MATRICES = setOf(2, 5, BT601)
private val AVIF_MORE_MATRICES = setOf(4, 7)
private const val HEIC_API = 28
private const val HEIC_FULL_RANGE_API = 29
private const val AVIF_API = 31
private const val WIDE_MATRIX_API = 33
private const val BT709_LIMITED_API = 34
private const val TEN_BIT_BT709_LIMITED_API = 35
private const val AVIF_MORE_MATRICES_API = 36
private const val TWELVE_BIT_AVIF_API = 36
private const val AVIF_HALF_FLOAT_MATRICES_API = 37
