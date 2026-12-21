package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.media.ImageSource

internal fun filterGraphText(
  spec: TextOverlay,
  capabilities: RenderCapabilities,
  attributes: Attributes,
): EffectResolution {
  spec.animationRefusal(attributes, spec.drawnRangeWithin(attributes.span))?.let {
    return EffectResolution.Unsupported(spec.id, it)
  }
  return spec.resolvedFrom(capabilities, { rasterizeText(spec.text, spec.style, attributes.layoutSize) }) { raster ->
    val transfer = attributes.hdrTransfer
    val picture =
      if (transfer == null) {
        GraphPicture.Opened(
          ImageSource.ofOwnedBytes(wideRgbaPng(raster.wideSamples(), raster.size.width, raster.size.height)),
        )
      } else {
        GraphPicture.Graded(hdrOverlayRaster(raster, transfer), transfer)
      }
    PlacedPicture(spec, picture, spec.placedOn(attributes.drawnTextSize(raster.size))).lowered(attributes)
  }
}

private fun StoredPicture.wideSamples(): IntArray {
  val rgba = (samples as StoredSamples.Rgba16).rgba
  return IntArray(rgba.size) { rgba[it].toInt() and SAMPLE_MASK }
}

private const val SAMPLE_MASK = 0xFFFF
