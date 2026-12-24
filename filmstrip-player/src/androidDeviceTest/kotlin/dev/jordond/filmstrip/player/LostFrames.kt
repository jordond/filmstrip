package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.media3.internal.preview.HELD_WITHOUT_REFERENCE
import dev.jordond.filmstrip.media3.internal.preview.MEDIA3_DROPS_IN_A_ROW
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import kotlin.math.roundToInt
import kotlin.time.Duration

internal enum class Judged { Blurred, Held, LetThrough }

internal data class DrawnFrame(
  val at: Duration,
  val index: Int,
  val judged: Judged,
)

internal fun lostFrames(
  drawn: List<Duration>,
  frameTime: Duration,
  frames: Int,
  standing: Duration? = null,
): List<DrawnFrame> {
  var held = 0
  var before = standing?.let { DrawnFrame(it, (it / frameTime).roundToInt(), Judged.Blurred) }
  return drawn.map { at ->
    val index = (at / frameTime).roundToInt()
    val last = before
    val judged =
      when {
        last?.index == index -> last.judged
        !losesReference(last?.index, index, frameTime) -> Judged.Blurred
        held < HELD_WITHOUT_REFERENCE && index < frames - 1 -> Judged.Held
        else -> Judged.LetThrough
      }
    if (last?.index != index) held = if (judged == Judged.Held) held + 1 else 0
    DrawnFrame(at, index, judged).also { before = it }
  }
}

private fun losesReference(
  before: Int?,
  index: Int,
  frameTime: Duration,
): Boolean {
  if (before == null) return index > 0
  val apart = index - before
  return apart > MEDIA3_DROPS_IN_A_ROW + 1 && frameTime * apart > SHUTTER_REACH
}
