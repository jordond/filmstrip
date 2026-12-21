package dev.jordond.filmstrip.effects.geometry

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.edit.EffectsBuilder
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.geometry.NormalizedRect

/**
 * Crop to an explicit rectangle.
 *
 * Rotation runs before crop, so [rect] is normalised to the rotated frame rather than to the source
 * frame.
 *
 * @property rect The region to keep, as fractions of the frame entering the crop.
 * @throws IllegalArgumentException when [rect] has no area or reaches outside the frame.
 */
@Immutable
@Poko
public class CropRect(
  public val rect: NormalizedRect,
) : EffectSpec {
  init {
    require(rect.isValid) { "A crop keeps a region of the frame, so $rect has to have area and lie inside it." }
  }

  override val id: EffectId get() = EffectIds.CROP_RECT

  override val stage: EffectStage get() = EffectStage.Geometry
}

/**
 * Crop to an explicit [rect], expressed in the frame rotation produced.
 */
public fun EffectsBuilder.crop(rect: NormalizedRect): EffectsBuilder = add(CropRect(rect))
