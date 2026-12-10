package dev.jordond.filmstrip.media3.internal

import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.bounds.FrameBounds
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import kotlin.time.Duration

internal class ShownFrames(
  val opens: Duration,
  val closes: Duration,
  val inputsUs: List<Long>,
  val outputsUs: List<Long>,
  val lengthUs: Long,
  val shown: List<Pair<Long, Long>>,
  val repeatsUs: Map<Long, List<Long>> = emptyMap(),
) {
  val decodedUs: Long get() = (closes - opens).inWholeMicroseconds

  companion object {
    fun of(
      clip: ResolvedClip,
      bounds: FrameBounds,
      frameRate: FrameRate,
      held: LongRange = LongRange.EMPTY,
      skipAfterUs: Long = 1L,
    ): ShownFrames? {
      val slots = outputSlotsOf(clip.span, frameRate)
      if (slots.isEmpty()) return null
      val samples = bounds.samples

      val slotsShowing = LinkedHashMap<Int, MutableList<Long>>()
      slots.forEach { slot ->
        val time = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, frameRate, clip.runStart)
        slotsShowing.getOrPut(checkNotNull(nearestSourceFrame(samples, time))) { mutableListOf() } += slot
      }
      val indices = slotsShowing.keys.toList()
      slotsShowing.getValue(indices.last()) += held
      val opens = samples[indices.first()]
      val writtenFrom = outputSlotTime(slots.first, frameRate)

      val inputs = mutableListOf<Long>()
      val outputs = mutableListOf<Long>()
      val shown = mutableListOf<Pair<Long, Long>>()
      val repeats = mutableMapOf<Long, List<Long>>()

      fun intoItem(slot: Long) = (outputSlotTime(slot, frameRate) - writtenFrom).inWholeMicroseconds
      indices.forEachIndexed { order, index ->
        val position = (samples[index] - opens).inWholeMicroseconds
        val showing = slotsShowing.getValue(index)
        val written = intoItem(showing.first())
        if (showing.size > 1) repeats[written] = showing.drop(1).map(::intoItem)
        inputs += position
        outputs += written
        shown += written to position
        val skipped = (indices.getOrNull(order + 1) ?: return@forEachIndexed) - index - 1
        if (skipped > 0 && skipAfterUs > 1L) {
          inputs += (samples[index + 1] - opens).inWholeMicroseconds
          outputs += written + skipAfterUs
        }
        if (skipped > 1 || (skipped > 0 && skipAfterUs <= 1L)) {
          inputs += (samples[index + skipped] - opens).inWholeMicroseconds
          outputs += written + skipAfterUs + skipped - 1
        }
      }

      val last = indices.last()
      return ShownFrames(
        opens = opens,
        closes = samples.getOrNull(last + 1) ?: bounds.end,
        inputsUs = inputs,
        outputsUs = outputs,
        lengthUs =
          (outputSlotTime(if (held.isEmpty()) slots.last + 1 else held.last + 1, frameRate) - writtenFrom)
            .inWholeMicroseconds,
        shown = shown,
        repeatsUs = repeats,
      )
    }
  }

  val lastShownUs: Long get() = shown.last().first

  fun leading(leadUs: Long): ShownFrames {
    if (leadUs == 0L) return this

    fun later(us: Long) = if (us == 0L) us else us + leadUs
    return ShownFrames(
      opens,
      closes,
      inputsUs,
      outputsUs.map(::later),
      lengthUs,
      shown.map { (written, position) -> later(written) to position },
      repeatsUs.entries.associate { (written, held) -> later(written) to held.map(::later) },
    )
  }

  fun endingAt(cutUs: Long): ShownFrames =
    ShownFrames(opens, closes, inputsUs, outputsUs, cutUs, shown, repeatsUs - lastShownUs)
}
