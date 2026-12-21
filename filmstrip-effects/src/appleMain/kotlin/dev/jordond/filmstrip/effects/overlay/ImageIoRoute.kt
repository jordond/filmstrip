package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.IDENTITY_MATRIX
import dev.jordond.filmstrip.color.NearestMatrix
import dev.jordond.filmstrip.color.YcbcrCoding
import dev.jordond.filmstrip.color.evaluator
import dev.jordond.filmstrip.color.nearestReadable
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.picture.heif.UnturnedHeif
import dev.jordond.filmstrip.picture.heif.heifWithExplicitCodestreamColor
import dev.jordond.filmstrip.picture.pictureWithoutOrientationTag
import dev.jordond.filmstrip.picture.pictureYcbcrCoding

internal fun imageIoRouteOf(bytes: ByteArray): PictureRoute {
  val coding =
    pictureYcbcrCoding(bytes)?.takeIf { it.colorKnown && it.codec != CodecKind.Other }
      ?: return explicitRoute(bytes)
  coding.refusal?.let { return PictureRoute.Refused(it) }
  val reading = coding.reading
  val evaluated = coding.bitDepth?.takeIf { coding.unsubsampled && it in EVALUATED_DEPTHS }
  val readable = if (evaluated != null && coding.fullRange) IMAGE_IO_MATRICES else IMAGE_IO_MATRICES - IDENTITY_MATRIX
  val nearest = checkNotNull(reading.nearestReadable(readable))
  return when {
    nearest.exact && coding.matrix in readable -> {
      explicitRoute(bytes)
    }
    nearest.exact -> {
      routed(restated(bytes, coding, nearest.matrix), NOT_RESTATED) { PictureRoute.Decoded(it) }
    }
    evaluated != null -> {
      routed(restated(bytes, coding, IDENTITY_MATRIX, fullRange = true), NOT_RESTATED) { identity ->
        PictureRoute.Evaluated(identity, reading.evaluator(evaluated, coding.fullRange), evaluated)
      }
    }
    !nearest.withinBound -> {
      PictureRoute.Refused(pastBound(nearest))
    }
    else -> {
      routed(restated(bytes, coding, nearest.matrix), NOT_RESTATED) {
        PictureRoute.Decoded(it, listOf(unreadMatrix(nearest)))
      }
    }
  }
}

internal fun explicitRoute(bytes: ByteArray): PictureRoute =
  when (val heif = heifWithExplicitCodestreamColor(bytes)) {
    is UnturnedHeif.Refused -> heif.refusal()
    is UnturnedHeif.Handed -> PictureRoute.Decoded(pictureWithoutOrientationTag(heif.bytes))
  }

/**
 * The cause an overlay picture reports when Apple's HEIF decoder does not read its matrix and it lands through
 * [nearest]'s, ending on [NearestMatrix.figures].
 *
 * ImageIO decodes through the identity matrix at full range on 4:4:4 samples at a depth in [EVALUATED_DEPTHS], BT.601
 * as 5 and 6, BT.709 and BT.2020, with 2 for unspecified decoded as BT.601. It takes a HEIC's matrix from the `nclx`
 * and its range from the codestream, and hands out none of a picture's samples under the identity matrix at limited
 * range, or of a twelve-bit HEIC's at limited range. A picture under any other matrix that is not 4:4:4 at a depth in
 * [EVALUATED_DEPTHS] is restated to the nearest matrix it reads.
 */
@InternalFilmstripApi
public fun unreadMatrix(nearest: NearestMatrix): Degradation =
  Degradation(
    DegradationReason.ColorSpaceConverted,
    "Apple's HEIF decoder does not read this picture's matrix, so its YCbCr samples are turned into RGB through " +
      "matrix ${nearest.matrix} instead, ${nearest.figures}.",
  )

internal fun pastBound(nearest: NearestMatrix): String =
  "Apple's HEIF decoder does not read this picture's matrix, and the nearest one it reads, matrix " +
    "${nearest.matrix}, would turn its YCbCr samples into RGB with ${nearest.figures}."

internal val IMAGE_IO_MATRICES: Set<Int> = setOf(0, 1, 2, 5, 6, 9)

internal val EVALUATED_DEPTHS: Set<Int> = setOf(8, 10)

internal const val UNRESTATED =
  "The picture's codestream could not be restated to a matrix Apple's HEIF decoder reads, so it would be turned " +
    "into RGB through a matrix filmstrip cannot name."

private val NOT_RESTATED = PictureRoute.Refused(UNRESTATED)
