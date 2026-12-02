package dev.jordond.filmstrip.effects.overlay

internal enum class DecoderRefusal(
  val message: String,
) {
  NoFrame(
    "Android's decoder on this API level hands back no picture for the overlay image. It decodes PNG, JPEG, WebP, " +
      "GIF and BMP, HEIC from API 28 and AVIF from API 31, and nothing it cannot parse.",
  ),

  AvifTenBitNoFrame(
    "Android's AVIF decoder on API 33 hands back no frame for a ten-bit AVIF, so this overlay picture cannot be " +
      "drawn on this API level.",
  ),

  HeicTwelveBitNoFrame(
    "Android's HEIC decoder hands back no frame for a twelve-bit HEIC on API 30, 31 and 33 to 37, and API 28, 29 and " +
      "32 are taken to do as those do, so this overlay picture cannot be drawn on this API level.",
  ),

  AvifTwelveBit(
    "Android's AVIF decoder draws a twelve-bit AVIF only on API 36. On API 31, 33 and 34 it hands back no frame " +
      "for one and on API 35 and 37 the wrong colors, and API 32 is taken to do as API 31 does, so this overlay " +
      "picture cannot be drawn on this API level.",
  ),
}
