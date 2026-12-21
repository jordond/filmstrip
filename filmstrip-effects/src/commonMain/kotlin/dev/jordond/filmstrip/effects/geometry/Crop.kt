package dev.jordond.filmstrip.effects.geometry

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.EffectsBuilder
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size

/**
 * Reframe to an aspect ratio, keeping the region around [anchor].
 *
 * @property aspect The target aspect ratio.
 * @property fit How the frame is fitted to [aspect]. [Fit.Crop] cuts the frame down to it. [Fit.Contain] and
 * [Fit.Stretch] make a canvas of [aspect] and letterbox or stretch the frame into it, and every effect after this one
 * runs on that canvas, bars included.
 * @property anchor Where the retained region sits when [fit] is [Fit.Crop]. Centred by default.
 */
@Immutable
@Poko
public class Crop(
  public val aspect: AspectRatio,
  public val fit: Fit = Fit.Crop,
  public val anchor: Anchor = Anchor.Center,
) : EffectSpec {
  override val id: EffectId get() = EffectIds.CROP

  override val stage: EffectStage get() = EffectStage.Geometry
}

/**
 * Reframe to [aspect], keeping the region around [anchor].
 */
public fun EffectsBuilder.crop(
  aspect: AspectRatio,
  fit: Fit = Fit.Crop,
  anchor: Anchor = Anchor.Center,
): EffectsBuilder = add(Crop(aspect, fit, anchor))

/**
 * Computes the region this crop keeps, as a fraction of the frame entering it.
 *
 * [Fit.Contain] and [Fit.Stretch] do not remove pixels, they place the frame in a canvas of [Crop.aspect]
 * instead.
 *
 * @return The retained rectangle, or [NormalizedRect.Full] when nothing is cropped away.
 */
public fun Crop.retainedRect(inputSize: Size): NormalizedRect {
  if (fit != Fit.Crop) return NormalizedRect.Full
  if (inputSize.width <= 0 || inputSize.height <= 0) return NormalizedRect.Full

  val inputAspect = inputSize.aspect
  val targetAspect = aspect.value
  if (targetAspect <= 0f || inputAspect <= 0f) return NormalizedRect.Full

  return if (inputAspect > targetAspect) {
    val width = targetAspect / inputAspect
    val left = ((1f - width) * anchor.x).coerceIn(0f, 1f - width)
    NormalizedRect(left = left, top = 0f, right = left + width, bottom = 1f)
  } else {
    val height = inputAspect / targetAspect
    val top = ((1f - height) * anchor.y).coerceIn(0f, 1f - height)
    NormalizedRect(left = 0f, top = top, right = 1f, bottom = top + height)
  }
}

/**
 * Whether this crop keeps every pixel of a frame of [inputSize], because the frame already has [Crop.aspect].
 *
 * Only [Fit.Crop] is read this way. [Fit.Contain] and [Fit.Stretch] place the frame in a canvas, which this does not
 * answer for.
 */
@InternalFilmstripApi
public fun Crop.keepsWholeFrame(inputSize: Size): Boolean =
  fit == Fit.Crop && retainedRect(inputSize) == NormalizedRect.Full

/**
 * Applies this rectangle to [inputSize].
 *
 * @return The frame size the crop produces, rounded down to whole pixels and never smaller than
 * 1x1.
 */
public fun NormalizedRect.applyTo(inputSize: Size): Size =
  Size(
    width = (inputSize.width * width).toInt().coerceAtLeast(1),
    height = (inputSize.height * height).toInt().coerceAtLeast(1),
  )
