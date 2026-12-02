package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.internal.ratioText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

internal fun solidInput(
  solid: MediaSource.Solid,
  clip: ResolvedClip,
  frameRate: FrameRate,
  transfer: HdrTransfer?,
): InputSource.Generated {
  val size = checkNotNull(clip.info.video) { "A laid solid always carries a picture." }.displaySize
  val length = (clip.end + 1.seconds * frameRate.denominator / frameRate.numerator).toDouble(DurationUnit.SECONDS)
  val frame = "s=${size.width}x${size.height}:r=${frameRate.ratioText}:d=${formatSeconds(length)}"
  if (transfer != null) return InputSource.Generated("color=$frame," + hdrPaintNodes(solid.color, transfer).render())

  val color = "color=c=${solidColor(solid.color)}:$frame"
  return InputSource.Generated(if (solid.color ushr ALPHA_SHIFT == OPAQUE) color else "$color,format=rgba")
}

private const val ALPHA_SHIFT = 24
private const val OPAQUE = 0xFF
