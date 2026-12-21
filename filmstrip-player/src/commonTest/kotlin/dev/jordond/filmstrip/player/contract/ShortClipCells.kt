package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.clipOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.NEAREST_FRAME_TIE
import kotlinx.coroutines.CancellationException
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class Cell(
  val edit: Composition,
  val reads: List<Read>,
  val writtenAtSpeed: Double? = null,
  val writtenFrames: Long? = null,
  val seam: Seam? = null,
) {
  val joinsClips: Boolean = edit.tracks.any { it.content != TrackContent.Audio && it.clips.size > 1 }
}

internal class Seam(
  val slot: Long,
  val whole: Composition,
  val differs: Boolean,
)

internal class Read(
  val slot: Long,
  val sourceFrame: Long,
)

internal class Cut(
  val trim: TimeRange,
  val speed: Double,
)

internal class PlacedClip(
  val cut: Cut,
  val span: TimeRange,
  val runStart: Duration = cut.trim.start,
) {
  fun clipOf(source: MediaSource) = Clip(source, cut.trim, speed = ClipSpeed.Constant(cut.speed))
}

internal class PlacedCut(
  val start: Duration,
  val end: Duration,
  val speed: Double,
) {
  fun at(opening: Duration) = Cut(TimeRange.of(opening + start, opening + end), speed)
}

internal val HALF_SECOND = 500.milliseconds

internal val OPENING = Cut(TimeRange.of(Duration.ZERO, HALF_SECOND), 1.0)
internal val CLOSING = Cut(TimeRange.of(HALF_SECOND, HALF_SECOND * 2), 1.0)

internal const val SPED_UP = 1.5

internal suspend fun runSides(vararg sides: Pair<String, suspend () -> Unit>) {
  val failures =
    sides.mapNotNull { (name, side) ->
      try {
        side()
        null
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failed: Throwable) {
        "$name: ${failed.message}"
      }
    }
  if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
}

internal fun runOf(vararg cuts: Cut): List<PlacedClip> {
  var opens = Duration.ZERO
  val placed = mutableListOf<PlacedClip>()
  cuts.forEach { cut ->
    val closes = opens + outputLengthOf(checkNotNull(cut.trim.duration), cut.speed)
    val before = placed.lastOrNull()?.takeIf { it.cut.trim.endExclusive == cut.trim.start && it.cut.speed == cut.speed }
    placed += PlacedClip(cut, TimeRange.of(opens, closes), before?.runStart ?: cut.trim.start)
    opens = closes
  }
  return placed
}

internal fun editOf(
  source: MediaSource,
  run: List<PlacedClip>,
) = Composition(listOf(Track(run.map { it.clipOf(source) })))

internal fun sitsOnATie(
  time: Duration,
  frameRate: FrameRate,
): Boolean {
  val frame = frameRate.period
  val before = frame * (time / frame).toLong().toDouble()
  return ((time - before) - (before + frame - time)).absoluteValue <= NEAREST_FRAME_TIE * 2
}
