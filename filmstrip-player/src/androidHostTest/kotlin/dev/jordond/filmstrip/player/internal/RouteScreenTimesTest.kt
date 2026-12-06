package dev.jordond.filmstrip.player.internal

import androidx.media3.common.C
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class RouteScreenTimesTest {
  @Test
  fun `a frame due later is counted once its display time has come`() {
    waitForDisplayMs(displayTimeNs = NOW_NS + 25_000_000L, nowNs = NOW_NS) shouldBe 25L
  }

  @Test
  fun `a wait part way through a millisecond rounds up so the count never runs ahead of the screen`() {
    waitForDisplayMs(displayTimeNs = NOW_NS + 12_400_000L, nowNs = NOW_NS) shouldBe 13L
  }

  @Test
  fun `a frame due now or already late is counted at once`() {
    waitForDisplayMs(displayTimeNs = NOW_NS, nowNs = NOW_NS) shouldBe 0L
    waitForDisplayMs(displayTimeNs = NOW_NS - 5_000_000L, nowNs = NOW_NS) shouldBe 0L
  }

  @Test
  fun `a frame with no display time is counted at once`() {
    waitForDisplayMs(displayTimeNs = C.TIME_UNSET, nowNs = NOW_NS) shouldBe 0L
  }

  @Test
  fun `each repeat of a held frame is shown its own slot after the frame it repeats`() {
    val times = RepeatDisplayTimes()
    val slots = listOf(PARENT_US, PARENT_US + SLOT_US, PARENT_US + 2 * SLOT_US)

    val shown = slots.map { times.displayTimeOf(it, PARENT_NS, EARLY_NS) }

    shown shouldBe slots.map { repeatDisplayTimeNs(PARENT_NS, PARENT_US, it) }
    shown shouldBe listOf(PARENT_NS, PARENT_NS + SLOT_US * 1_000, PARENT_NS + 2 * SLOT_US * 1_000)
  }

  @Test
  fun `a frame released at its own time keeps that time`() {
    val times = RepeatDisplayTimes()
    times.displayTimeOf(PARENT_US, PARENT_NS, EARLY_NS)

    times.displayTimeOf(PARENT_US + SLOT_US, PARENT_NS + 40_000_000L, EARLY_NS) shouldBe PARENT_NS + 40_000_000L
  }

  @Test
  fun `a redraw of the held frame is shown at its own time and not as a repeat`() {
    val times = RepeatDisplayTimes()
    times.displayTimeOf(PARENT_US, PARENT_NS, EARLY_NS)
    times.displayTimeOf(PARENT_US + SLOT_US, PARENT_NS, EARLY_NS)

    times.displayTimeOf(PARENT_US, PARENT_NS, EARLY_NS) shouldBe PARENT_NS
  }

  @Test
  fun `frames with no display time are never taken for repeats`() {
    val times = RepeatDisplayTimes()
    times.displayTimeOf(PARENT_US, C.TIME_UNSET, EARLY_NS)

    times.displayTimeOf(PARENT_US + SLOT_US, C.TIME_UNSET, EARLY_NS) shouldBe C.TIME_UNSET
  }

  @Test
  fun `a frame that reaches the screen after its display time starts its repeats from when it is shown`() {
    val times = RepeatDisplayTimes()
    val shownNs = PARENT_NS + LATE_NS
    times.displayTimeOf(PARENT_US, PARENT_NS, shownNs) shouldBe PARENT_NS

    times.displayTimeOf(PARENT_US + SLOT_US, PARENT_NS, shownNs + 2_000_000L) shouldBe
      repeatDisplayTimeNs(shownNs, PARENT_US, PARENT_US + SLOT_US)
  }

  @Test
  fun `a parent media3 moves early is spread over the slots after it`() {
    val times = RepeatDisplayTimes()
    times.displayTimeOf(PARENT_US, PARENT_NS, EARLY_NS)
    times.displayTimeOf(PARENT_US + SLOT_US, PARENT_NS, EARLY_NS)
    val cadenceNs = PARENT_NS + 2 * SLOT_US * 1_000
    val handedNs = cadenceNs - STEP_NS

    val shown = times.displayTimeOf(PARENT_US + 2 * SLOT_US, handedNs, EARLY_NS)
    val repeat = times.displayTimeOf(PARENT_US + 3 * SLOT_US, handedNs, EARLY_NS)
    val next = times.displayTimeOf(PARENT_US + 4 * SLOT_US, handedNs + 2 * SLOT_US * 1_000, EARLY_NS)

    shown shouldBe cadenceNs - SLOT_US * 1_000 / 3
    repeat shouldBe shown + SLOT_US * 1_000
    next shouldBe handedNs + 2 * SLOT_US * 1_000
  }

  @Test
  fun `a parent half a slot late is shown a third of a slot past its cadence`() {
    val times = RepeatDisplayTimes()
    times.displayTimeOf(PARENT_US, PARENT_NS, EARLY_NS)
    val handedNs = PARENT_NS + SLOT_US * 1_000 + SLOT_US * 1_000 / 2

    times.displayTimeOf(PARENT_US + SLOT_US, handedNs, EARLY_NS) shouldBe
      PARENT_NS + SLOT_US * 1_000 + SLOT_US * 1_000 / 3
  }

  @Test
  fun `a parent a slot early with media3's vsync snap on top is spread like a smaller step`() {
    val times = RepeatDisplayTimes()
    times.displayTimeOf(PARENT_US, PARENT_NS, EARLY_NS)
    times.displayTimeOf(PARENT_US + SLOT_US, PARENT_NS, EARLY_NS)
    val cadenceNs = PARENT_NS + 2 * SLOT_US * 1_000
    val handedNs = cadenceNs - SLOT_US * 1_000 - 400_000L

    times.displayTimeOf(PARENT_US + 2 * SLOT_US, handedNs, EARLY_NS) shouldBe cadenceNs - SLOT_US * 1_000 / 3
  }

  @Test
  fun `a parent further off its cadence than media3 ever moves one keeps the time media3 gave it`() {
    val times = RepeatDisplayTimes()
    times.displayTimeOf(PARENT_US, PARENT_NS, EARLY_NS)
    val handedNs = PARENT_NS + 3 * SLOT_US * 1_000

    times.displayTimeOf(PARENT_US + SLOT_US, handedNs, EARLY_NS) shouldBe handedNs
  }

  @Test
  fun `frames handed while the player stands keep the times media3 gave them`() {
    val times = RepeatDisplayTimes(playing = { false })
    val shuttled = (0..3).map { PARENT_NS + it * SLOT_US * 1_000 }

    val shown =
      shuttled.mapIndexed { index, handedNs ->
        times.displayTimeOf(PARENT_US + 3 * index * SLOT_US, handedNs, EARLY_NS)
      }

    shown shouldBe shuttled
  }

  @Test
  fun `the first parent after a play keeps the time media3 gave it`() {
    var playing = false
    val times = RepeatDisplayTimes(playing = { playing })
    times.displayTimeOf(PARENT_US, PARENT_NS, EARLY_NS)
    playing = true
    val handedNs = PARENT_NS + SLOT_US * 1_000 - STEP_NS

    times.displayTimeOf(PARENT_US + SLOT_US, handedNs, EARLY_NS) shouldBe handedNs
  }

  private companion object {
    const val PARENT_US = 733_333L
    const val PARENT_NS = 5_000_000_000L
    const val SLOT_US = 33_333L
    const val EARLY_NS = PARENT_NS - 20_000_000L
    const val LATE_NS = 22_000_000L
    const val STEP_NS = 20_000_000L

    const val NOW_NS = 9_000_000_000L
  }
}
