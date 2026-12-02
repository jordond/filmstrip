package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import kotlin.time.Duration

internal fun Invocation.previewLanding(at: Duration): Duration {
  if (seekBase == null) return Duration.ZERO
  val frameRate = output.frameRate
  return outputSlotTime(outputSlotOf(at, frameRate), frameRate)
}

internal fun Invocation.previewSeek(at: Duration): Duration {
  val landing = previewLanding(at)
  if (heldTail.isEmpty()) return landing
  val frameRate = output.frameRate
  return minOf(landing, outputSlotTime(heldTail.first - 1, frameRate))
}

internal fun Invocation.previewFrames(at: Duration): PreviewFrames {
  val slots = videoSlots
  if (seekBase == null || slots == null) return PreviewFrames(rendered = null, held = 0)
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
