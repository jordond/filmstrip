package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import kotlin.time.Duration

internal fun Invocation.previewLanding(at: Duration): Duration = windowLanding(seeks.isNotEmpty(), output.frameRate, at)

internal fun Invocation.previewSeek(at: Duration): Duration =
  windowSeek(seeks.isNotEmpty(), output.frameRate, heldTail, at)

internal fun windowLanding(
  seeks: Boolean,
  frameRate: FrameRate,
  at: Duration,
): Duration = if (seeks) outputSlotTime(outputSlotOf(at, frameRate), frameRate) else Duration.ZERO

internal fun windowSeek(
  seeks: Boolean,
  frameRate: FrameRate,
  heldTail: LongRange,
  at: Duration,
): Duration {
  val landing = windowLanding(seeks, frameRate, at)
  if (heldTail.isEmpty()) return landing
  return minOf(landing, outputSlotTime(heldTail.first - 1, frameRate))
}

internal fun Invocation.previewFrames(at: Duration): PreviewFrames {
  val slots = videoSlots
  if (seeks.isEmpty() || slots == null) return PreviewFrames(rendered = null, held = 0)
  val frameRate = output.frameRate
  val remaining = (slots - outputSlotOf(previewLanding(at), frameRate)).coerceAtLeast(0)
  if (heldTail.isEmpty()) return PreviewFrames(rendered = remaining, held = 0)

  val rendered = minOf(remaining, heldTail.first - outputSlotOf(previewSeek(at), frameRate))
  return PreviewFrames(rendered = rendered, held = remaining - rendered)
}

internal class PreviewFrames(
  val rendered: Long?,
  val held: Long,
)
