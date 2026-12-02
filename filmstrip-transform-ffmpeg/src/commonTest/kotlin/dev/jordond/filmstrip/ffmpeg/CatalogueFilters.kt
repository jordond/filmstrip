package dev.jordond.filmstrip.ffmpeg

internal val CATALOGUE_FILTERS: Set<String> =
  setOf(
    "amix",
    "concat",
    "crop",
    "drawtext",
    "eq",
    "format",
    "geq",
    "hflip",
    "hue",
    "lut3d",
    "lutrgb",
    "lutyuv",
    "overlay",
    "pad",
    "rotate",
    "scale",
    "setpts",
    "split",
    "transpose",
    "vflip",
    "zoompan",
  )

internal val VHS_FILTERS: Set<String> =
  setOf("scale", "format", "split", "pad", "geq", "gblur", "lut2", "crop", "setpts")

internal val VHS_EDGE_FILTERS: Set<String> = setOf("extractplanes", "mergeplanes", "maskedmerge", "hstack", "setsar")

internal val FILM_FILTERS: Set<String> =
  setOf(
    "scale",
    "format",
    "split",
    "mergeplanes",
    "geq",
    "convolution",
    "fillborders",
    "pad",
    "transpose",
    "mix",
    "lutrgb",
    "lut2",
    "setpts",
  )

internal val CRT_FILTERS: Set<String> =
  setOf(
    "scale",
    "format",
    "split",
    "premultiply",
    "unpremultiply",
    "remap",
    "maskedmerge",
    "mergeplanes",
    "blend",
    "lutrgb",
    "movie",
    "null",
  )

internal val LUT_FILTERS: Set<String> = setOf("scale", "format", "lut3d")

internal val NIGHT_VISION_FILTERS: Set<String> =
  setOf(
    "scale",
    "format",
    "split",
    "geq",
    "extractplanes",
    "mergeplanes",
    "colorchannelmixer",
    "blend",
    "lut1d",
    "movie",
    "lutrgb",
    "setpts",
  )

internal val GLITCH_FILTERS: Set<String> = setOf("scale", "format", "geq", "setpts")
