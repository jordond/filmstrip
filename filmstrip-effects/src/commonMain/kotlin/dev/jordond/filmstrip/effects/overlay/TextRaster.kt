package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.RenderFeature

internal sealed interface TextRaster<out T> {
  sealed interface Made<out T> : TextRaster<T>

  class Drawn<out T>(
    val pixels: T,
  ) : Made<T>

  data object Empty : TextRaster<Nothing>

  class Refused(
    val reason: String,
  ) : Made<Nothing>
}

internal inline fun <T> TextOverlay.resolvedFrom(
  capabilities: RenderCapabilities,
  rasterize: () -> TextRaster<T>,
  resolve: (T) -> EffectResolution,
): EffectResolution {
  if (!capabilities.has(RenderFeature.TextRendering)) return EffectResolution.Unsupported(id, NO_TEXT_RENDERING)
  return when (val drawn = rasterize()) {
    is TextRaster.Drawn -> resolve(drawn.pixels)
    is TextRaster.Empty -> EffectResolution.Unsupported(id, EMPTY_TEXT)
    is TextRaster.Refused -> EffectResolution.Unsupported(id, drawn.reason)
  }
}

internal const val NO_TEXT_RENDERING = "This device cannot rasterise text into a frame."

internal const val EMPTY_TEXT = "The text and its style leave nothing to draw."
