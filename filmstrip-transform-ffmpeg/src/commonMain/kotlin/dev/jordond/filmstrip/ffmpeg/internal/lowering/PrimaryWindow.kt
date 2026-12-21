package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.time.Duration

internal class PrimaryWindow(
  val slot: Long,
  private val firsts: List<Long>,
  private val ends: List<Long>,
  private val frameRate: FrameRate,
) {
  val time: Duration = outputSlotTime(slot, frameRate)

  fun dropped(index: Int): Boolean = ends[index] <= slot

  fun windowed(index: Int): Boolean = !dropped(index) && firsts[index] <= slot

  fun skipped(index: Int): Long = if (windowed(index)) slot - firsts[index] else 0L

  fun clipStart(index: Int): Duration = outputSlotTime(firsts[index], frameRate)

  val windowedIndices: List<Int> get() = firsts.indices.filter(::windowed)
}

internal fun primaryWindowOf(
  slot: Long,
  firsts: List<Long>,
  ends: List<Long>,
  frameRate: FrameRate,
): PrimaryWindow? = PrimaryWindow(slot, firsts, ends, frameRate).takeIf { it.windowedIndices.isNotEmpty() }

internal fun ResolvedComposition.primaryWindow(
  frameRate: FrameRate,
  opens: Duration,
  slotsOf: (ResolvedClip) -> Long,
): PrimaryWindow? {
  val primary = tracks.firstOrNull() ?: return null
  val eligible =
    opens > Duration.ZERO &&
      primary.clips.size > 1 &&
      !primary.looping &&
      primary.start == Duration.ZERO &&
      path != ExportPath.Copy &&
      tracks.drop(1).all { it.content == TrackContent.Audio }
  if (!eligible) return null

  val firsts = primary.clips.map { outputSlotOf(it.span.start, frameRate) }
  val ends =
    primary.clips.mapIndexed { index, clip ->
      val slots = slotsOf(clip)
      if (slots > 0) firsts[index] + slots else outputSlotOf(clip.span.endExclusive ?: clip.span.start, frameRate)
    }
  return primaryWindowOf(outputSlotOf(opens, frameRate), firsts, ends, frameRate)
}
