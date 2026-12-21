package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.absoluteValue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal val NEAREST_SEEK_TOLERANCE: Duration = 250.milliseconds

internal val NEAREST_KEY_READ_DEADLINE: Duration = 300.milliseconds

/**
 * Where a nearest seek lands.
 *
 * @property time The slot the seek shows.
 * @property onKey Whether [time] is the slot of a sync sample.
 * @property keyAt The time the sync sample is stamped at on the composition's timeline, which is at or before [time].
 * It is [time] when the seek is not on a key.
 * @property sourceSpan How much of its source the clip under the seek plays between two times on the composition's
 * timeline. It is the time between them when the seek is not on a key.
 */
internal class NearestSeekLanding(
  val time: Duration,
  val onKey: Boolean,
  val keyAt: Duration = time,
  val sourceSpan: (from: Duration, to: Duration) -> Duration = { from, to -> to - from },
)

internal suspend fun ResolvedComposition.nearestSeekLanding(
  target: Duration,
  deadline: Duration = NEAREST_KEY_READ_DEADLINE,
  read: suspend (source: MediaSource, ask: KeyAsk) -> SyncNeighbours?,
): NearestSeekLanding {
  val exact = seekLandingOf(target)
  val unsnapped = NearestSeekLanding(exact, onKey = false)
  val slot = outputSlotOf(exact, frameRate)
  val primary = tracks.firstOrNull() ?: return unsnapped
  if (slot in heldTail || primary.looping) return unsnapped
  val clip = primary.clips.firstOrNull { slot in outputSlotsOf(it.span, frameRate) } ?: return unsnapped
  if (clip.source.heldFor != null || primary.clips.any { it.mixesAt(slot) }) return unsnapped
  val at = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, frameRate, clip.runStart)
  val from = clip.sourceTimeAt(exact - NEAREST_SEEK_TOLERANCE).coerceIn(clip.start, clip.end)
  val to = clip.sourceTimeAt(exact + NEAREST_SEEK_TOLERANCE).coerceIn(clip.start, clip.end)
  val neighbours =
    withTimeoutOrNull(deadline) { read(clip.source, KeyAsk(at, from, to)) } ?: return unsnapped
  val key =
    listOfNotNull(neighbours.before, neighbours.after)
      .mapNotNull { sync -> clip.firstSlotAtOrAfter(sync, this)?.let { sync to it } }
      .map { (sync, slot) ->
        NearestSeekLanding(
          time = outputSlotTime(slot, frameRate),
          onKey = true,
          keyAt = clip.span.start + clip.speed.outputOffsetAt(sync - clip.start),
          sourceSpan = { from, to -> clip.sourceTimeAt(to) - clip.sourceTimeAt(from) },
        )
      }.filter { (it.time - exact).absoluteValue <= NEAREST_SEEK_TOLERANCE }
      .minByOrNull { (it.time - exact).absoluteValue }
  return key ?: unsnapped
}

internal val KEY_WARM_REACH: Duration = 15.seconds

internal class KeyWarmAsk(
  val source: MediaSource,
  val ask: KeyAsk,
)

internal fun ResolvedComposition.keyWarmAsk(
  position: Duration,
  reach: Duration,
): KeyWarmAsk? {
  val primary = tracks.firstOrNull()?.takeIf { !it.looping } ?: return null
  val slot = outputSlotOf(seekLandingOf(position), frameRate)
  val clip = primary.clips.firstOrNull { slot in outputSlotsOf(it.span, frameRate) } ?: return null
  if (clip.source.heldFor != null) return null
  val at = clip.sourceTimeAt(position).coerceIn(clip.start, clip.end)
  return KeyWarmAsk(
    clip.source,
    KeyAsk(at, (at - reach).coerceAtLeast(clip.start), (at + reach).coerceAtMost(clip.end)),
  )
}

private fun ResolvedClip.mixesAt(slot: Long): Boolean =
  transitionIn?.slots?.contains(slot) == true || transitionOut?.slots?.contains(slot) == true

private fun ResolvedClip.firstSlotAtOrAfter(
  key: Duration,
  composition: ResolvedComposition,
): Long? {
  val rate = composition.frameRate
  val slots = outputSlotsOf(span, rate)

  fun timeOf(slot: Long) = sourceTimeOfSlot(start, span.start, speed, slot, rate, runStart)
  var slot = outputSlotOf(span.start + speed.outputOffsetAt(key - start), rate).coerceIn(slots.first, slots.last)
  while (slot > slots.first && timeOf(slot - 1) >= key) slot--
  while (slot <= slots.last && timeOf(slot) < key) slot++
  return slot.takeIf { it <= slots.last }
}
