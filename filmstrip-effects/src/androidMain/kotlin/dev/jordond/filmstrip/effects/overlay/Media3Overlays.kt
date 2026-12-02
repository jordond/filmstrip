package dev.jordond.filmstrip.effects.overlay

import androidx.media3.common.OverlaySettings
import androidx.media3.effect.StaticOverlaySettings
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import android.util.Pair as AndroidPair
import androidx.media3.effect.OverlayEffect as Media3OverlayEffect

/**
 * How many overlays one [Media3OverlayEffect] may carry.
 *
 * `OverlayShaderProgram` compiles a single GL program that samples the frame plus every overlay,
 * and a GL program has sixteen sampler units. Overlays beyond this belong in a second
 * [Media3OverlayEffect], which costs one more pass rather than failing: the shader program's constructor
 * refuses a longer list, and it is built on the GL thread when the input stream is registered, so a
 * violation surfaces mid-export rather than while planning.
 */
@InternalFilmstripApi
public const val MAX_OVERLAYS_PER_EFFECT: Int = 15

internal fun OverlayPlacement.toOverlaySettings(
  bitmap: Size,
  opacity: Float,
  hdrLuminance: Float = OverlaySettings.DEFAULT_HDR_LUMINANCE_MULTIPLIER,
): StaticOverlaySettings = AnimatedOverlaySettings(hdrLuminance).update(this, bitmap, opacity).fixed()

internal fun StaticOverlaySettings.hidden(): StaticOverlaySettings = fixed(alpha = 0f)

internal class AnimatedOverlaySettings(
  var hdrLuminance: Float = OverlaySettings.DEFAULT_HDR_LUMINANCE_MULTIPLIER,
) : OverlaySettings {
  private var alpha: Float = OverlaySettings.DEFAULT_ALPHA_SCALE
  private var overlay: AndroidPair<Float, Float> = OverlaySettings.DEFAULT_OVERLAY_FRAME_ANCHOR
  private var background: AndroidPair<Float, Float> = OverlaySettings.DEFAULT_BACKGROUND_FRAME_ANCHOR
  private var scale: AndroidPair<Float, Float> = OverlaySettings.DEFAULT_SCALE

  override fun getAlphaScale(): Float = alpha

  override fun getOverlayFrameAnchor(): AndroidPair<Float, Float> = overlay

  override fun getBackgroundFrameAnchor(): AndroidPair<Float, Float> = background

  override fun getScale(): AndroidPair<Float, Float> = scale

  override fun getHdrLuminanceMultiplier(): Float = hdrLuminance

  fun update(
    placement: OverlayPlacement,
    bitmap: Size,
    opacity: Float,
  ): OverlaySettings {
    alpha = opacity.coerceAtLeast(0f)
    overlay = overlay.movedTo(placement.overlayAnchor.ndcX(), placement.overlayAnchor.ndcY())
    background = background.movedTo(placement.frameAnchor.ndcX(), placement.frameAnchor.ndcY())
    scale =
      scale.movedTo(
        placement.size.width.ratioTo(bitmap.width),
        placement.size.height.ratioTo(bitmap.height),
      )
    return this
  }
}

private fun OverlaySettings.fixed(alpha: Float = alphaScale): StaticOverlaySettings =
  StaticOverlaySettings
    .Builder()
    .setOverlayFrameAnchor(overlayFrameAnchor.first, overlayFrameAnchor.second)
    .setBackgroundFrameAnchor(backgroundFrameAnchor.first, backgroundFrameAnchor.second)
    .setScale(scale.first, scale.second)
    .setAlphaScale(alpha)
    .setHdrLuminanceMultiplier(hdrLuminanceMultiplier)
    .build()

private fun AndroidPair<Float, Float>.movedTo(
  x: Float,
  y: Float,
): AndroidPair<Float, Float> {
  val heldX: Float = first
  val heldY: Float = second
  return if (heldX == x && heldY == y) this else AndroidPair(x, y)
}

private fun Anchor.ndcX(): Float = (2f * x - 1f).coerceIn(-1f, 1f)

private fun Anchor.ndcY(): Float = (1f - 2f * y).coerceIn(-1f, 1f)

private fun Int.ratioTo(native: Int): Float = if (native <= 0) 1f else toFloat() / native

internal fun media3OverlayResolution(
  effect: PlatformEffect,
  transfer: HdrTransfer?,
  limits: List<DecoderLimit> = emptyList(),
): EffectResolution {
  val causes = limits.map { it.cause } + listOfNotNull(HLG_SCENE_LIGHT.takeIf { transfer == HdrTransfer.Hlg })
  return if (causes.isEmpty()) EffectResolution.Resolved(effect) else EffectResolution.Degraded(effect, causes)
}

internal val HLG_SCENE_LIGHT: Degradation =
  Degradation(
    DegradationReason.ApproximateAlgorithm,
    "On an HLG grade media3 blends an overlay into the frame in scene light rather than display light. " +
      "Opaque texels land where a fill of their color does, and soft edges and partial opacity land a " +
      "little darker than the same blend on the other backends.",
  )
