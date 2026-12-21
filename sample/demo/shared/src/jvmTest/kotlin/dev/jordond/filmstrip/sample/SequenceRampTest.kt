package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class SequenceRampTest {
  @Test
  fun `easing to slow ramps the middle third of the kept source and maps time along the ramp`() {
    val sequence = Sequence()
    sequence.addProbed(FIRST, 10.seconds)
    val eased =
      sequence.addProbed(SECOND, 6.seconds).apply {
        speed = 2.0
        easeToSlow = true
      }
    val start = sequence.clipStarts()[1]
    val run = eased.duration!!

    eased.clip().speed shouldBe
      ClipSpeed.Ramp(
        listOf(
          SpeedPoint(2.seconds, 1.0, Easing.EaseInOut),
          SpeedPoint(3.seconds, 0.25, Easing.EaseInOut),
          SpeedPoint(4.seconds, 1.0),
        ),
      )
    (run > 6.seconds) shouldBe true
    sequence.timeOf(eased.id, 2.seconds) shouldBe start + 2.seconds
    sequence.timeOf(eased.id, 5.seconds) shouldBe start + run - 1.seconds
    val slowest = sequence.timeOf(eased.id, 3.seconds)!!
    (sequence.sourceTimeOf(eased.id, slowest)!! - 3.seconds).absoluteValue shouldBeLessThanOrEqualTo 1.nanoseconds

    sequence.reset()
    eased.easeToSlow shouldBe false
  }

  private companion object {
    val FIRST = MediaSource.ofPath("/tmp/first.mp4")
    val SECOND = MediaSource.ofPath("/tmp/second.mp4")
  }
}
