package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A preview opened in the tail a primary holds under something longer: the last frame is delivered to the
 * end, with what it carried.
 */
class FfmpegPreviewHeldTailMediaTest : FfmpegPreviewCase() {
  // The clip has no frame past its own end to seek to, so a scrub into the held tail opens on the last one it covers
  // and the graph clones it from there. Every frame to the end is the one reading forward reaches on that last slot,
  // which is also what a thumbnail or a readback takes first, and the stream still says it opened where the scrub
  // landed.
  @Test
  fun `a scrub into the held tail delivers the primary's last frame to the end`() =
    runTest(timeout = TIMEOUT) {
      val edit = underBed()
      val resolved = resolved(edit)
      val rate = resolved.output.frameRate
      val at = insideTail(resolved)
      val held = forwardFrame(edit, outputSlotTime(resolved.heldTail.first - 1, rate))

      val stream = open(edit, at)
      val delivered = mutableListOf<ByteArray>()
      try {
        while (true) delivered += stream.next() ?: break
        stream.startPosition shouldBe outputSlotTime(outputSlotOf(at, rate), rate)
      } finally {
        stream.close()
      }

      delivered.size shouldBe (resolved.videoSlots - outputSlotOf(at, rate)).toInt()
      delivered.forEachIndexed { index, frame ->
        withClue("frame $index of the scrub is not the primary's last") { frame.contentEquals(held).shouldBeTrue() }
      }
    }

  // The overlay's window closes with the primary, so a branch carried to the scrub itself reads a time past it and
  // draws nothing. The branch is carried to the slot the clip opens on instead, so the held frame carries the overlay
  // the way the export's does.
  @Test
  fun `a scrub into the held tail draws the overlay the last frame carried`() =
    runTest(timeout = TIMEOUT) {
      val closing = underBed(watermark(visibleDuring = CLOSES_WITH_PRIMARY))
      val resolved = resolved(closing)
      val rate = resolved.output.frameRate
      val at = insideTail(resolved)

      val landed = firstFrame(closing, at)

      val lastCovered = outputSlotTime(resolved.heldTail.first - 1, rate)
      withClue("the scrub drew another frame than the last") {
        landed.contentEquals(forwardFrame(closing, lastCovered)).shouldBeTrue()
      }
      val hidden = firstFrame(underBed(watermark(opacity = 0f)), at)
      withClue("the held frame carries no overlay") { landed.contentEquals(hidden).shouldBeFalse() }
    }

  // The fade on the composition runs the whole bed, so it is still moving when the primary runs out, and the tail
  // only holds still if it freezes the frame the last covered slot finished on, fade included. Playing from a few
  // slots short of the tail into its middle, every frame is the one reading forward from the head writes on its slot,
  // which runs the export's graph from where the export does, and every tail frame is that held one.
  @Test
  fun `playing from a scrub into the held tail freezes the last covered frame`() =
    runTest(timeout = TIMEOUT) {
      val faded = underBed(watermark(animation = fade(inDuration = FIXTURE_LENGTH)))
      val resolved = resolved(faded)
      val rate = resolved.output.frameRate
      val tail = resolved.heldTail
      val lastCovered = tail.first - 1
      val opening = tail.first - PLAY_IN_SLOTS
      val middle = tail.first + (tail.last - tail.first) / 2

      val forward = frames(faded, Duration.ZERO, (middle + 1).toInt())
      val held = forward[lastCovered.toInt()]
      val scrub = outputSlotTime(lastCovered, rate)
      withClue("the fade had not begun") {
        held.contentEquals(firstFrame(underBed(watermark(opacity = 0f)), scrub)).shouldBeFalse()
      }
      withClue("the fade was over before the tail") {
        held.contentEquals(firstFrame(underBed(watermark()), scrub)).shouldBeFalse()
      }

      val played = frames(faded, outputSlotTime(opening, rate), (middle - opening + 1).toInt())
      val strayed =
        (opening..middle).filterNot { slot -> played[(slot - opening).toInt()].contentEquals(forward[slot.toInt()]) }
      val moved = (tail.first..middle).filterNot { slot -> played[(slot - opening).toInt()].contentEquals(held) }
      withClue("slots played differently than reading from the head") { strayed shouldBe emptyList() }
      withClue("tail slots that are not the frame slot $lastCovered finished on") { moved shouldBe emptyList() }

      // Landing the scrub itself on the last covered slot rather than short of it, the edge the split works out from.
      // The graph still renders that one frame and the pump holds it over the same tail.
      val playedFromEdge = frames(faded, scrub, (middle - lastCovered + 1).toInt())
      val strayedFromEdge =
        (lastCovered..middle).filterNot { slot ->
          playedFromEdge[(slot - lastCovered).toInt()].contentEquals(forward[slot.toInt()])
        }
      withClue("slots played from the edge differently than reading from the head") {
        strayedFromEdge shouldBe emptyList()
      }
    }

  // With the overlay on the primary's own clip, its branch ends on the merge, and a scrub onto the clip's last slot or
  // into the tail opens that branch on its last frame alone. Both scrubs deliver the frame reading forward reaches on
  // that last slot, with the overlay drawn on it, and reading forward does not hold the frame before it there.
  @Test
  fun `a scrub onto a clip overlay's last slot or into the tail delivers the clip's last frame`() =
    runTest(timeout = TIMEOUT) {
      val marked = underBed(watermark(), onClip = true)
      val hidden = underBed(watermark(opacity = 0f), onClip = true)
      val resolved = resolved(marked)
      val rate = resolved.output.frameRate
      val covered = resolved.heldTail.first
      val forward = frames(marked, Duration.ZERO, covered.toInt())
      val last = forward.last()
      withClue("reading forward holds the frame before the last") {
        last.contentEquals(forward[forward.size - 2]).shouldBeFalse()
      }

      listOf(outputSlotTime(covered - 1, rate), insideTail(resolved)).forEach { at ->
        val landed = firstFrame(marked, at)
        withClue("the scrub to $at delivered another frame than the clip's last") {
          landed.contentEquals(last).shouldBeTrue()
        }
        withClue("the scrub to $at drew no overlay") { landed.contentEquals(firstFrame(hidden, at)).shouldBeFalse() }
      }
    }

  // The fixture's first second as the primary under the whole fixture laid as an audio track, which runs a second past
  // it, with [overlay] on the composition or on the primary's own clip.
  private fun underBed(
    overlay: ImageOverlay? = null,
    onClip: Boolean = false,
  ): Composition {
    withClue("the fixture ${landscape.absolutePath} was not downloaded") { landscape.isFile.shouldBeTrue() }
    val source = MediaSource.of(landscape.absolutePath)
    val primary =
      Clip(source, TimeRange.of(Duration.ZERO, 1.seconds), effects = listOfNotNull(overlay.takeIf { onClip }))
    return Composition(
      tracks =
        listOf(
          Track(listOf(primary)),
          Track(listOf(Clip(source)), content = TrackContent.Audio),
        ),
      effects = listOfNotNull(overlay.takeIf { !onClip }),
    )
  }

  // The middle of the held tail and a third of a slot on, so the scrub lands on a slot it is not sitting on.
  private fun insideTail(resolved: ResolvedComposition): Duration {
    val tail = resolved.heldTail
    return outputSlotTime(tail.first + (tail.last - tail.first) / 2, resolved.output.frameRate) + OFF_SLOT
  }

  private companion object {
    // A window over the second half of the one second primary laid over the bed, closing with it, and a third of a
    // frame period for a scrub to sit off its slot by.
    val CLOSES_WITH_PRIMARY = TimeRange.of(500.milliseconds, 1.seconds)
    val OFF_SLOT = 10.milliseconds

    // Past the two frames each clip clones ahead of its cut, so a play from there runs the clip's own frames out first.
    const val PLAY_IN_SLOTS = 3L
  }
}
