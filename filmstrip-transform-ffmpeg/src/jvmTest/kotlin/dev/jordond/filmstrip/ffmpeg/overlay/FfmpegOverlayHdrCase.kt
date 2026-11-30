package dev.jordond.filmstrip.ffmpeg.overlay

import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.CAPABILITIES
import dev.jordond.filmstrip.ffmpeg.support.HdrRender.attributes
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.pngOf
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import kotlin.time.Duration.Companion.seconds

/**
 * What the ffmpeg HDR overlay suites share: the graded clips and overlays they plan, and the helpers that
 * export one and read where it landed.
 */
abstract class FfmpegOverlayHdrCase {
  internal fun overlay(
    color: Int,
    opacity: Float = 1f,
    animation: OverlayAnimation? = null,
  ): ImageOverlay =
    ImageOverlay(
      image = ImageSource.ofBytes(pngOf(color, OVERLAY_SIZE)),
      corner = Corner.TopStart,
      opacity = opacity,
      animation = animation,
    )

  internal fun resolve(
    spec: EffectSpec,
    transfer: HdrTransfer,
  ): EffectResolution? = BuiltInEffectResolver().resolve(spec, CAPABILITIES, attributes(transfer, 2.seconds))

  internal companion object {
    // Far enough along the bar that the rectangle at a quarter of the slide and the one at three quarters do not
    // overlap, and short of the bar's far end.
    const val SLIDE_FRACTION = 0.3f
    val RAMP = 1.seconds
  }
}
