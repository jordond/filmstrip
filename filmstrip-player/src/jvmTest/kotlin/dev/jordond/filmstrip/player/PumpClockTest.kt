package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.internal.LineClock
import dev.jordond.filmstrip.player.internal.MonotonicPumpClock
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class PumpClockTest {
  private val time = TestTimeSource()
  private val sink = FakeSink()
  private var stalls = 0
  private var written = 1_000_000L

  private fun clock() = LineClock(sink, MonotonicPumpClock(time), time, { written }) { stalls++ }

  @Test
  fun `the monotonic clock is due a frame when its time has passed`() {
    val clock = MonotonicPumpClock(time)
    clock.begin(2.seconds)

    clock.untilDue(2.seconds + 40.milliseconds) shouldBe 40.milliseconds
    time += 40.milliseconds
    clock.untilDue(2.seconds + 40.milliseconds) shouldBe 0.milliseconds
  }

  @Test
  fun `a line clock follows the frames played, and a frame in the middle of the range waits for them`() {
    val clock = clock()
    clock.begin(1.seconds)
    clock.linePlaying()
    sink.playedFrames = 24_000

    clock.untilDue(1.5.seconds).let { it shouldBeLessThanOrEqualTo 0.milliseconds }
    clock.untilDue(1.6.seconds) shouldBeGreaterThan 0.milliseconds
  }

  @Test
  fun `between two reports a line clock never passes the next chunk`() {
    val clock = clock()
    clock.begin(1.seconds)
    clock.linePlaying()
    sink.playedFrames = 4_800
    clock.untilDue(1.1.seconds)
    time += 1.seconds

    clock.untilDue(1.2.seconds) shouldBeGreaterThan 0.milliseconds
  }

  @Test
  fun `a line clock that was never played runs on the fallback`() {
    val clock = clock()
    clock.begin(1.seconds)
    time += 80.milliseconds

    clock.untilDue(1.08.seconds) shouldBe 0.milliseconds
  }

  @Test
  fun `a line clock hands over to the fallback from where it was`() {
    val clock = clock()
    clock.begin(1.seconds)
    clock.linePlaying()
    sink.playedFrames = 48_000
    clock.untilDue(2.seconds)
    clock.handOver()
    clock.untilDue(2.seconds)
    time += 100.milliseconds

    clock.untilDue(2.1.seconds) shouldBe 0.milliseconds
    clock.untilDue(2.2.seconds) shouldBeGreaterThan 0.milliseconds
  }

  @Test
  fun `a line that stops moving with audio queued hands over to the fallback and says so once`() {
    val clock = clock()
    clock.begin(1.seconds)
    clock.linePlaying()
    sink.playedFrames = 4_800
    clock.untilDue(1.1.seconds)
    time += 600.milliseconds

    clock.untilDue(1.2.seconds) shouldBeGreaterThan 0.milliseconds
    stalls shouldBe 1
    time += 100.milliseconds
    clock.untilDue(1.2.seconds) shouldBe 0.milliseconds
    clock.untilDue(1.3.seconds) shouldBeGreaterThan 0.milliseconds
    stalls shouldBe 1
  }

  @Test
  fun `a line with nothing queued is not a stall`() {
    val clock = clock()
    written = 4_800
    clock.begin(1.seconds)
    clock.linePlaying()
    sink.playedFrames = 4_800
    clock.untilDue(1.1.seconds)
    time += 2.seconds

    clock.untilDue(1.2.seconds)
    stalls shouldBe 0
  }

  @Test
  fun `a line that is slow to start is not a stall`() {
    val clock = clock()
    clock.begin(1.seconds)
    time += 2.seconds
    clock.linePlaying()
    clock.untilDue(1.1.seconds)
    time += 200.milliseconds

    clock.untilDue(1.2.seconds)
    stalls shouldBe 0
  }

  @Test
  fun `a hand over asked from another thread is taken by the next read of the clock`() {
    val clock = clock()
    clock.begin(1.seconds)
    clock.linePlaying()
    sink.playedFrames = 48_000
    clock.untilDue(2.seconds)
    clock.handOver()
    clock.handOver()
    clock.untilDue(2.seconds)
    time += 100.milliseconds

    clock.untilDue(2.1.seconds) shouldBe 0.milliseconds
    clock.untilDue(2.2.seconds) shouldBeGreaterThan 0.milliseconds
  }

  @Test
  fun `a resume holds the next frame for the sound that is still a frame behind it`() {
    val clock = clock()
    clock.begin(1.seconds)
    clock.linePlaying()
    sink.playedFrames = 4_800
    clock.untilDue(1.1.seconds)
    clock.lineStopped()

    clock.resume(shown = 1.1.seconds, next = 1.1333.seconds)
    clock.linePlaying()

    clock.untilDue(1.1333.seconds) shouldBeGreaterThan 0.milliseconds
  }

  @Test
  fun `a resume on the fallback shows the next frame at once`() {
    val clock = MonotonicPumpClock(time)

    clock.resume(shown = 1.1.seconds, next = 1.1333.seconds)

    clock.untilDue(1.1333.seconds) shouldBe 0.milliseconds
  }
}
