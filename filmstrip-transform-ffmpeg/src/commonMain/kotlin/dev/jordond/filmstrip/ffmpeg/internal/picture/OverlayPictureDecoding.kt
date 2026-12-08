package dev.jordond.filmstrip.ffmpeg.internal.picture

import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillAsk
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillReads
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain

internal expect fun decodingOverlayPictures(
  resolvers: List<EffectResolver>,
  toolchain: Toolchain,
): List<EffectResolver>

internal expect suspend fun stillPicturesOf(
  toolchain: Toolchain,
  asks: List<StillAsk>,
): StillReads
