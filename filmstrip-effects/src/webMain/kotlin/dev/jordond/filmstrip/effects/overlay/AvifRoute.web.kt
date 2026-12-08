package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.IDENTITY_MATRIX
import dev.jordond.filmstrip.color.NearestMatrix
import dev.jordond.filmstrip.color.YcbcrCoding
import dev.jordond.filmstrip.color.YcbcrReading
import dev.jordond.filmstrip.color.equivalentCode
import dev.jordond.filmstrip.color.evaluator
import dev.jordond.filmstrip.color.nearestReadable
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.picture.heif.UnturnedHeif
import dev.jordond.filmstrip.picture.heif.heifCodedSizeRefusal
import dev.jordond.filmstrip.picture.heif.heifWithExplicitCodestreamColor
import dev.jordond.filmstrip.picture.pictureHasAlphaOf
import dev.jordond.filmstrip.picture.pictureYcbcrCoding

internal fun avifRouteOf(bytes: ByteArray): PictureRoute {
  heifCodedSizeRefusal(bytes)?.let { return PictureRoute.Refused(it) }
  val parsed = pictureYcbcrCoding(bytes)
  val route = colorRoute(bytes, parsed)
  val depth = parsed?.bitDepth?.takeIf { parsed.codec == CodecKind.Av1 && it > EVALUATED_DEPTH }
  if (depth == null || route !is PictureRoute.Decoded) return route
  return PictureRoute.Decoded(route.bytes, route.limits + eightBitDecode(depth))
}

internal fun deepAvifCoding(bytes: ByteArray): YcbcrCoding? {
  if (heifCodedSizeRefusal(bytes) != null || pictureHasAlphaOf(bytes)) return null
  val coding = pictureYcbcrCoding(bytes) ?: return null
  val depth = coding.bitDepth ?: return null
  val deep = coding.codec == CodecKind.Av1 && depth > EVALUATED_DEPTH
  return coding.takeIf { deep && it.colorKnown && it.refusal == null }
}

private fun colorRoute(
  bytes: ByteArray,
  parsed: YcbcrCoding?,
): PictureRoute {
  val coding =
    parsed?.takeIf { it.colorKnown && it.codec == CodecKind.Av1 }
      ?: return explicitRoute(bytes)
  coding.refusal?.let { return PictureRoute.Refused(it) }
  val reading = coding.reading
  if (derivedByChrome(coding)) return explicitRoute(bytes)
  val readable = chromeMatrices(coding.fullRange).let { if (coding.unsubsampled) it else it - IDENTITY_MATRIX }
  val exact = reading.equivalentCode()?.takeIf { it in readable }
  return when {
    exact != null && coding.matrix in readable -> {
      explicitRoute(bytes)
    }
    exact != null -> {
      routed(restated(bytes, coding, exact), NOT_RESTATED) { PictureRoute.Decoded(it) }
    }
    coding.unsubsampled && coding.bitDepth == EVALUATED_DEPTH -> {
      routed(restated(bytes, coding, IDENTITY_MATRIX, fullRange = true), NOT_RESTATED) { identity ->
        PictureRoute.Evaluated(identity, reading.evaluator(EVALUATED_DEPTH, coding.fullRange), EVALUATED_DEPTH)
      }
    }
    else -> {
      nearestRoute(bytes, coding, checkNotNull(reading.nearestReadable(readable)))
    }
  }
}

private fun nearestRoute(
  bytes: ByteArray,
  coding: YcbcrCoding,
  nearest: NearestMatrix,
): PictureRoute {
  if (!nearest.withinBound) return PictureRoute.Refused(pastBound(nearest))
  return routed(restated(bytes, coding, nearest.matrix), NOT_RESTATED) {
    PictureRoute.Decoded(it, listOf(unreadMatrix(nearest)))
  }
}

internal fun chromeMatrices(fullRange: Boolean): Set<Int> =
  if (fullRange) FULL_RANGE_MATRICES else LIMITED_RANGE_MATRICES

internal fun unreadMatrix(nearest: NearestMatrix): Degradation =
  Degradation(
    DegradationReason.ColorSpaceConverted,
    "Chrome's AVIF decoder does not read this picture's matrix at its range, so its YCbCr samples are turned into " +
      "RGB through matrix ${nearest.matrix} instead, ${nearest.figures}.",
  )

internal fun eightBitDecode(bitDepth: Int): Degradation =
  Degradation(
    DegradationReason.PrecisionReduced,
    "Chrome decodes an AVIF into eight bits a channel, so this picture stored at $bitDepth bits a sample loses the " +
      "steps between eight-bit codes.",
  )

internal fun pastBound(nearest: NearestMatrix): String =
  "Chrome's AVIF decoder does not read this picture's matrix at its range, and the nearest one it reads, matrix " +
    "${nearest.matrix}, would turn its YCbCr samples into RGB with ${nearest.figures}."

internal const val UNRESTATED =
  "The picture's codestream could not be restated to a matrix Chrome's AVIF decoder reads, so it would be turned " +
    "into RGB through a matrix filmstrip cannot name."

internal const val EVALUATED_DEPTH = 8

private val NOT_RESTATED = PictureRoute.Refused(UNRESTATED)

private val FULL_RANGE_MATRICES = setOf(0, 1, 2, 4, 5, 6, 7, 8, 9)
private val LIMITED_RANGE_MATRICES = FULL_RANGE_MATRICES - YCGCO

private fun derivedByChrome(coding: YcbcrCoding): Boolean =
  coding.matrix == CHROMATICITY_DERIVED && coding.reading is YcbcrReading.KrKb &&
    coding.reading.equivalentCode() == null

private fun explicitRoute(bytes: ByteArray): PictureRoute =
  when (val heif = heifWithExplicitCodestreamColor(bytes)) {
    is UnturnedHeif.Refused -> heif.refusal()
    is UnturnedHeif.Handed -> PictureRoute.Decoded(heif.bytes)
  }

private const val CHROMATICITY_DERIVED = 12
private const val YCGCO = 8
