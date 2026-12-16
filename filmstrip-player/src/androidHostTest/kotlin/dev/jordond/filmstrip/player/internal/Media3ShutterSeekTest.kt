package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.media3.internal.preview.SeekHold
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.AFTER_AT
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.FIRST_AT
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.HELD_AT
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.LATER_AT
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
class Media3ShutterSeekTest {
  private val posted = ArrayDeque<Runnable>()

  private val gate = RouteSeekGate(SeekHold(), { it.run() }) { posted += it }

  private val handed = mutableListOf<Long>()

  private var positionMs = AFTER_AT.inWholeMilliseconds

  private fun TestScope.rig(
    gate: RouteSeekGate? = null,
    playing: Boolean = false,
    scrubbing: Boolean = false,
    splitsLeads: Boolean = false,
    references: List<Duration> = listOf(EARLIER_AT, BEFORE_AT),
  ): HeldPinRig =
    HeldPinRig(this, playing = playing, scrubbing = scrubbing, gate = gate, splitsLeads = splitsLeads).also { rig ->
      rig.references = { references }
      every { rig.player.currentPosition } answers { positionMs }
      every { rig.player.seekTo(any<Long>()) } answers {
        handed += firstArg<Long>()
        positionMs = firstArg()
      }
    }

  private fun TestScope.seek(
    rig: HeldPinRig,
    to: Duration,
    onLanded: (Duration) -> Unit = {},
  ) {
    rig.seeks.seek(to, SeekAccuracy.Exact, wrap = false, onLanded)
    runCurrent()
  }

  private fun frameOf(stream: Int) {
    gate.admits(stream)
    while (posted.isNotEmpty()) posted.removeFirst().run()
  }

  private val Duration.ms: Long get() = inWholeMilliseconds

  @Test
  fun `a paused seek on the route draws the references ahead of the slot`() =
    runTest {
      val rig = rig(gate)

      seek(rig, FIRST_AT)
      frameOf(stream = 1)
      frameOf(stream = 2)

      handed shouldBe listOf(EARLIER_AT.ms, BEFORE_AT.ms, FIRST_AT.ms)
      rig.hidden.shouldBeNull()
    }

  @Test
  fun `landing on a reference answers nothing and landing on the slot does`() =
    runTest {
      val rig = rig(gate)

      seek(rig, FIRST_AT)

      rig.seeks.landsOn(EARLIER_AT.ms) shouldBe false
      rig.seeks.landsOn(BEFORE_AT.ms) shouldBe false
      rig.seeks.landsOn(FIRST_AT.ms) shouldBe true
    }

  @Test
  fun `a paused seek off the route goes to the reference alone and hides it`() =
    runTest {
      val rig = rig(references = listOf(BEFORE_AT))

      seek(rig, HELD_AT)

      handed shouldBe listOf(BEFORE_AT.ms)
      rig.hidden shouldBe BEFORE_AT..FIRST_AT
    }

  @Test
  fun `the playhead of a seek that rests on a hidden reference is the slot it shows`() =
    runTest {
      val rig = rig(references = listOf(BEFORE_AT))
      var landed: Duration? = null

      seek(rig, HELD_AT) { landed = it }
      rig.platformMs = positionMs
      rig.seeks.frameDrawn()
      runCurrent()

      landed shouldBe HELD_AT
      rig.seeks.position() shouldBe HELD_AT
    }

  @Test
  fun `a seek to the reference the player rests hidden on is carried out`() =
    runTest {
      val rig = rig(references = listOf(BEFORE_AT))
      seek(rig, FIRST_AT)
      rig.seeks.frameDrawn()
      runCurrent()
      rig.references = { emptyList() }
      handed.clear()

      seek(rig, BEFORE_AT)

      handed shouldBe listOf(seekNudgeMs(BEFORE_AT.ms), BEFORE_AT.ms)
      rig.hidden.shouldBeNull()
    }

  @Test
  fun `a seek to the slot shown over a hidden reference is skipped like any other`() =
    runTest {
      val rig = rig(references = listOf(BEFORE_AT))
      var landed = 0
      seek(rig, FIRST_AT)
      rig.seeks.frameDrawn()
      runCurrent()
      rig.references = { emptyList() }
      handed.clear()

      seek(rig, FIRST_AT) { landed++ }

      landed shouldBe 1
      rig.hidden shouldBe BEFORE_AT..FIRST_AT
    }

  @Test
  fun `a seek feeding more hidden frames than the graph holds seeks on to the slot once the reference is kept`() =
    runTest {
      val rig = rig(splitsLeads = true, references = listOf(BEFORE_AT))

      seek(rig, FIRST_AT)
      handed shouldBe listOf(BEFORE_AT.ms)

      checkNotNull(rig.reseek).invoke()

      handed shouldBe listOf(BEFORE_AT.ms, FIRST_AT.ms)
    }

  @Test
  fun `a seek of a playing player draws no reference`() =
    runTest {
      val rig = rig(gate, playing = true)

      seek(rig, FIRST_AT)

      handed shouldBe listOf(seekNudgeMs(FIRST_AT.ms))
    }

  @Test
  fun `a scrub draws the reference ahead of each seek`() =
    runTest {
      val rig = rig(gate, playing = true, scrubbing = true, references = listOf(BEFORE_AT))

      seek(rig, FIRST_AT)
      frameOf(stream = 1)

      handed shouldBe listOf(BEFORE_AT.ms, FIRST_AT.ms)
    }

  @Test
  fun `a resting graph is led to its slot again and answers no seek`() =
    runTest {
      val rig = rig(gate, references = listOf(BEFORE_AT))

      rig.seeks.lead(FIRST_AT)
      runCurrent()
      frameOf(stream = 1)
      handed shouldBe listOf(BEFORE_AT.ms, FIRST_AT.ms)
      rig.seeks.target shouldBe FIRST_AT

      rig.seeks.frameDrawn()
      runCurrent()

      rig.seeks.target.shouldBeNull()
      rig.seeks.position() shouldBe FIRST_AT
    }

  @Test
  fun `a seek in flight is not led away from`() =
    runTest {
      val rig = rig(gate, references = emptyList())
      seek(rig, LATER_AT)

      rig.seeks.lead(FIRST_AT)
      runCurrent()

      rig.seeks.target shouldBe LATER_AT
    }

  @Test
  fun `a play from a hidden reference starts on the slot shown over it`() =
    runTest {
      val rig = rig(references = listOf(BEFORE_AT))
      seek(rig, FIRST_AT)
      rig.seeks.frameDrawn()
      runCurrent()
      handed.clear()

      rig.seeks.resume(FIRST_AT, rig.seeks.seeksAsked)
      rig.playing shouldBe false
      runCurrent()

      handed.last() shouldBe FIRST_AT.ms
      rig.playing shouldBe true
      rig.hidden.shouldBeNull()
      rig.seeks.position() shouldBe FIRST_AT
    }

  @Test
  fun `a play asked before the hidden reference was drawn starts on the slot too`() =
    runTest {
      val rig = rig(references = listOf(BEFORE_AT))
      var landed: Duration? = null
      seek(rig, FIRST_AT) { landed = it }

      rig.seeks.resume(FIRST_AT, rig.seeks.seeksAsked)
      runCurrent()
      rig.seeks.frameDrawn()
      runCurrent()

      handed.last() shouldBe FIRST_AT.ms
      rig.playing shouldBe true
      landed shouldBe FIRST_AT
    }

  @Test
  fun `a scrub that snaps to a key frame goes straight to it`() =
    runTest {
      val rig = rig(scrubbing = true, references = listOf(BEFORE_AT))
      rig.nearest = { NearestSeekLanding(FIRST_AT, onKey = true) }

      rig.seeks.seek(FIRST_AT, SeekAccuracy.Nearest, wrap = false) { }
      runCurrent()

      handed.last() shouldBe FIRST_AT.ms
      handed.contains(BEFORE_AT.ms) shouldBe false
      rig.hidden.shouldBeNull()
      rig.keyReach.reachUsFor(PRIMARY_TRACK) shouldBeGreaterThan 0
    }

  @Test
  fun `a seek to a slot drawn without its reference is carried out`() =
    runTest {
      val rig = rig(references = emptyList())
      seek(rig, FIRST_AT)
      rig.seeks.frameDrawn()
      runCurrent()
      rig.references = { listOf(BEFORE_AT) }
      handed.clear()

      seek(rig, FIRST_AT)

      handed shouldBe listOf(BEFORE_AT.ms)
    }

  @Test
  fun `a resting graph opens on the hidden reference`() =
    runTest {
      val rig = rig(references = listOf(BEFORE_AT))

      val opensMs = rig.open(plays = false)
      runCurrent()
      rig.platformMs = opensMs

      opensMs shouldBe BEFORE_AT.ms
      rig.hidden shouldBe BEFORE_AT..FIRST_AT
      rig.seeks.position() shouldBe FIRST_AT
    }

  @Test
  fun `a graph about to play opens on its slot`() =
    runTest {
      val rig = rig(references = listOf(BEFORE_AT))

      rig.open(plays = true) shouldBe FIRST_AT.ms
      rig.hidden.shouldBeNull()
    }

  @Test
  fun `a resting graph on the route opens through its references`() =
    runTest {
      val rig = rig(gate)

      val opensMs = rig.open(plays = false)
      gate.admits(1) shouldBe true
      gate.wants(0) shouldBe false
      frameOf(stream = 1)
      frameOf(stream = 2)
      runCurrent()

      opensMs shouldBe EARLIER_AT.ms
      handed shouldBe listOf(BEFORE_AT.ms, FIRST_AT.ms)
    }

  @Test
  fun `a pause on a frame that waits for the next one seeks back to the slot shown once`() =
    runTest {
      val rig = playingPast(waits = true)

      rig.seeks.pause(AFTER_AT)
      rig.seeks.keptBack()
      runCurrent()
      frameOf(stream = 1)

      handed shouldBe listOf(seekNudgeMs(FIRST_AT.ms), FIRST_AT.ms)
    }

  @Test
  fun `a frame that waits after the pause seeks back to the slot shown`() =
    runTest {
      val rig = playingPast(waits = false)
      rig.seeks.pause(AFTER_AT)
      runCurrent()
      handed.shouldBeEmpty()

      gate.queued(WAITING_NS)
      gate.keepsBack(WAITING_NS, waits = true) shouldBe true
      rig.seeks.keptBack()
      runCurrent()
      frameOf(stream = 1)

      handed shouldBe listOf(seekNudgeMs(FIRST_AT.ms), FIRST_AT.ms)
    }

  @Test
  fun `a pause with no frame waiting seeks nowhere`() =
    runTest {
      val rig = playingPast(waits = false)

      rig.seeks.pause(AFTER_AT)
      runCurrent()

      handed.shouldBeEmpty()
    }

  @Test
  fun `a frame that waits while the player plays seeks nowhere`() =
    runTest {
      val rig = playingPast(waits = true)

      rig.seeks.keptBack()
      runCurrent()

      handed.shouldBeEmpty()
    }

  private fun TestScope.playingPast(waits: Boolean): HeldPinRig {
    val rig = rig(gate, playing = true, references = emptyList())
    rig.resting = FIRST_AT
    gate.queued(SHOWN_NS)
    gate.streamOf(SHOWN_NS)
    gate.queued(WAITING_NS)
    gate.keepsBack(WAITING_NS, waits) shouldBe waits
    return rig
  }

  private fun HeldPinRig.open(plays: Boolean): Long =
    seeks.open(player, FIRST_AT, FIRST_AT, plays, seeks.rest(FIRST_AT, FIRST_AT)).also { positionMs = it }

  private companion object {
    const val SHOWN_NS = 7_000_000_000L
    const val WAITING_NS = 7_100_000_000L
    val EARLIER_AT = FIRST_AT - (AFTER_AT - LATER_AT) * 2
    val BEFORE_AT = FIRST_AT - (AFTER_AT - LATER_AT)
  }
}
