package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import android.text.SpannableString
import androidx.media3.common.OverlaySettings
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.StaticOverlaySettings
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.geometry.Size
import kotlin.time.Duration.Companion.microseconds
import androidx.media3.common.util.Size as Media3Size
import androidx.media3.effect.OverlayEffect as Media3OverlayEffect
import androidx.media3.effect.TextOverlay as Media3TextOverlay

internal class RasterOverlay(
  private val bitmap: Bitmap,
  private val spec: OverlayEffect,
  private val placement: OverlayPlacement,
  private val raster: Size,
  private val drawnRange: TimeRange,
  private val hdrLuminance: Float = OverlaySettings.DEFAULT_HDR_LUMINANCE_MULTIPLIER,
  cells: CellBitmaps? = null,
) : Media3TextOverlay() {
  private val textures: CellTextures? = cells?.let(::CellTextures)
  private val visible: StaticOverlaySettings = placement.toOverlaySettings(raster, 1f, hdrLuminance)
  private val hidden: StaticOverlaySettings = visible.hidden()
  private val animated = AnimatedOverlaySettings(hdrLuminance)

  private var sampledAt: Long = UNSAMPLED
  private var sampled: OverlaySettings = visible

  override fun getText(presentationTimeUs: Long): SpannableString = EMPTY

  override fun getBitmap(presentationTimeUs: Long): Bitmap = bitmap

  override fun getTextureId(presentationTimeUs: Long): Int =
    textures?.textureAt(presentationTimeUs) ?: super.getTextureId(presentationTimeUs)

  override fun getTextureSize(presentationTimeUs: Long): Media3Size =
    textures?.size ?: super.getTextureSize(presentationTimeUs)

  override fun release() {
    textures?.release()
    super.release()
  }

  override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
    if (presentationTimeUs != sampledAt) {
      sampled = settingsAt(presentationTimeUs)
      sampledAt = presentationTimeUs
    }
    return sampled
  }

  private fun settingsAt(presentationTimeUs: Long): OverlaySettings {
    val frame = spec.frameWithin(drawnRange, presentationTimeUs.microseconds) ?: return hidden
    val luminance = textures?.luminanceAt(presentationTimeUs)
    if (frame == OverlayFrame.Identity && luminance == null) return visible
    if (luminance != null) animated.hdrLuminance = luminance
    val moved = if (frame == OverlayFrame.Identity) placement else placement.animatedBy(frame)
    return animated.update(moved, raster, frame.opacity)
  }

  private companion object {
    val EMPTY = SpannableString("")

    const val UNSAMPLED = Long.MIN_VALUE
  }
}
