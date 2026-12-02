package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.NearestMatrix
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason

internal sealed class DecoderLimit(
  val reason: DegradationReason,
  val message: String,
) {
  val cause: Degradation
    get() = Degradation(reason, message)

  data object EightBitCut : DecoderLimit(
    DegradationReason.PrecisionReduced,
    "This Android decodes the overlay image into eight bits a sample, so a picture stored at sixteen bits loses " +
      "the steps between eight-bit codes.",
  )

  data object AvifTwelveBitCut : DecoderLimit(
    DegradationReason.PrecisionReduced,
    "Android's AVIF decoder on API 36 decodes a twelve-bit AVIF only into eight bits a sample, so this picture " +
      "loses the steps between eight-bit codes.",
  )

  data object AvifBeforeApi33 : DecoderLimit(
    DegradationReason.ColorSpaceConverted,
    "Android's AVIF decoder on API 31 reads every AVIF at limited range, and API 32 is taken to as well, so on this " +
      "API level this full range picture's YCbCr samples are turned into RGB at a range its file does not record.",
  )

  data object HeicBeforeApi29 : DecoderLimit(
    DegradationReason.ColorSpaceConverted,
    "Android's HEIC decoder on API 28 reads every HEIC at limited range, so on this API level this full range " +
      "picture's YCbCr samples are turned into RGB at a range its file does not record.",
  )

  data class LandedThrough(
    val avif: Boolean,
    val nearest: NearestMatrix,
  ) : DecoderLimit(
      DegradationReason.ColorSpaceConverted,
      "${decoderName(avif)} on this API level does not read this picture's matrix, so its YCbCr samples are turned " +
        "into RGB through matrix ${nearest.matrix} instead, ${nearest.figures}.",
    )
}

internal fun decoderName(avif: Boolean): String = if (avif) "Android's AVIF decoder" else "Android's HEIC decoder"
