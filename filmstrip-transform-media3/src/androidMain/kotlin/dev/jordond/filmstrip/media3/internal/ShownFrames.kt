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

  val writtenUs: List<Long>
    get() = (shown as? MicrosPairs)?.let { MicrosList(it.firstUs) } ?: shown.map { it.first }

  val positionsUs: List<Long>
    get() = (shown as? MicrosPairs)?.let { MicrosList(it.secondUs) } ?: shown.map { it.second }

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

      val runIndices = LongArrayBuilder()
      val runFirsts = LongArrayBuilder()
      val runLasts = LongArrayBuilder()
      slots.forEach { slot ->
        val time = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, frameRate, clip.runStart)
        val index = checkNotNull(nearestSourceFrame(samples, time)).toLong()
        if (runIndices.size > 0 && runIndices.last() == index) {
          runLasts.setLast(slot)
        } else {
          runIndices.add(index)
          runFirsts.add(slot)
          runLasts.add(slot)
        }
      }
      val runs = runIndices.size
      val opens = samples[runIndices[0].toInt()]
      val writtenFrom = outputSlotTime(slots.first, frameRate)

      val inputs = LongArrayBuilder()
      val outputs = LongArrayBuilder()
      val shownWritten = LongArray(runs)
      val shownPositions = LongArray(runs)
      val repeats = mutableMapOf<Long, List<Long>>()

      fun intoItem(slot: Long) = (outputSlotTime(slot, frameRate) - writtenFrom).inWholeMicroseconds
      for (order in 0..<runs) {
        val index = runIndices[order].toInt()
        val position = (samples[index] - opens).inWholeMicroseconds
        val written = intoItem(runFirsts[order])
        val tail = if (order == runs - 1) held else LongRange.EMPTY
        val repeatCount = (runLasts[order] - runFirsts[order]).toInt() + tail.count()
        if (repeatCount > 0) {
          val repeated = LongArray(repeatCount)
          var at = 0
          for (slot in runFirsts[order] + 1..runLasts[order]) repeated[at++] = intoItem(slot)
          for (slot in tail) repeated[at++] = intoItem(slot)
          repeats[written] = MicrosList(repeated)
        }
        inputs.add(position)
        outputs.add(written)
        shownWritten[order] = written
        shownPositions[order] = position
        if (order == runs - 1) break
        val skipped = runIndices[order + 1].toInt() - index - 1
        if (skipped > 0 && skipAfterUs > 1L) {
          inputs.add((samples[index + 1] - opens).inWholeMicroseconds)
          outputs.add(written + skipAfterUs)
        }
        if (skipped > 1 || (skipped > 0 && skipAfterUs <= 1L)) {
          inputs.add((samples[index + skipped] - opens).inWholeMicroseconds)
          outputs.add(written + skipAfterUs + skipped - 1)
        }
      }

      val last = runIndices[runs - 1].toInt()
      val skips = inputs.size > runs
      return ShownFrames(
        opens = opens,
        closes = samples.getOrNull(last + 1) ?: bounds.end,
        inputsUs = MicrosList(if (skips) inputs.build() else shownPositions),
        outputsUs = MicrosList(if (skips) outputs.build() else shownWritten),
        lengthUs =
          (outputSlotTime(if (held.isEmpty()) slots.last + 1 else held.last + 1, frameRate) - writtenFrom)
            .inWholeMicroseconds,
        shown = MicrosPairs(shownWritten, shownPositions),
        repeatsUs = repeats,
      )
    }
  }

  val lastShownUs: Long get() = shown.last().first

  fun leading(leadUs: Long): ShownFrames {
    if (leadUs == 0L) return this

    fun later(us: Long) = if (us == 0L) us else us + leadUs
    val outputs = outputsUs.packed()
    val written = writtenUs.packed()
    val ledOutputs = LongArray(outputs.size) { later(outputs[it]) }
    val ledWritten = if (written === outputs) ledOutputs else LongArray(written.size) { later(written[it]) }
    return ShownFrames(
      opens,
      closes,
      inputsUs,
      MicrosList(ledOutputs),
      lengthUs,
      MicrosPairs(ledWritten, positionsUs.packed()),
      repeatsUs.entries.associate { (written, held) ->
        later(written) to MicrosList(LongArray(held.size) { later(held[it]) })
      },
    )
  }

  fun endingAt(cutUs: Long): ShownFrames =
    ShownFrames(opens, closes, inputsUs, outputsUs, cutUs, shown, repeatsUs - lastShownUs)
}
