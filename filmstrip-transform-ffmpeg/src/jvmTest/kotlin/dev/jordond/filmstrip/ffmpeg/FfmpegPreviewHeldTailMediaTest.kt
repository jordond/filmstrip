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

class FfmpegPreviewHeldTailMediaTest : FfmpegPreviewCase() {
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

      val playedFromEdge = frames(faded, scrub, (middle - lastCovered + 1).toInt())
      val strayedFromEdge =
        (lastCovered..middle).filterNot { slot ->
          playedFromEdge[(slot - lastCovered).toInt()].contentEquals(forward[slot.toInt()])
        }
      withClue("slots played from the edge differently than reading from the head") {
        strayedFromEdge shouldBe emptyList()
      }
    }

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

  private fun underBed(
    overlay: ImageOverlay? = null,
    onClip: Boolean = false,
  ): Composition {
    withClue("the fixture ${landscape.absolutePath} was not downloaded") { landscape.isFile.shouldBeTrue() }
    val source = MediaSource.ofPath(landscape.absolutePath)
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

  private fun insideTail(resolved: ResolvedComposition): Duration {
    val tail = resolved.heldTail
    return outputSlotTime(tail.first + (tail.last - tail.first) / 2, resolved.output.frameRate) + OFF_SLOT
  }

  private companion object {
    val CLOSES_WITH_PRIMARY = TimeRange.of(500.milliseconds, 1.seconds)
    val OFF_SLOT = 10.milliseconds

    const val PLAY_IN_SLOTS = 3L
  }
}
