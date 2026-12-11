package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.preview.SeekHold
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.AFTER_AT
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.FIRST_AT
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.HELD_AT
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
class Media3ReplayStartTest {
  @Test
  fun `a play from a later slot of a hold starts the player right behind the seek back to its first slot`() =
    runTest {
      val rig = HeldPinRig(this, playing = false, deferred = true)

      rig.seeks.resume(at = HELD_AT, asked = rig.seeks.seeksAsked)

      rig.playing shouldBe false
      runCurrent()
      rig.runQueued()
      verifyOrder {
        rig.player.seekTo(FIRST_AT.inWholeMilliseconds)
        rig.player.playWhenReady = true
      }
      rig.playing shouldBe true
    }

  @Test
  fun `a play from a held first slot on the route starts the player once the seek's first frame is drawn`() =
    runTest {
      val (rig, gate) = routeReplay()
      val first = FIRST_AT.inWholeMilliseconds

      verifyOrder {
        rig.player.seekTo(seekNudgeMs(first))
        rig.player.seekTo(first)
      }
      rig.playing shouldBe false
      gate.admits(1) shouldBe false
      gate.admits(2) shouldBe true

      rig.seeks.frameDrawn()
      rig.runQueued()

      verify(exactly = 1) { rig.player.playWhenReady = true }
      rig.playing shouldBe true
    }

  @Test
  fun `a pause before the route replay's first frame is drawn leaves the player paused`() =
    runTest {
      val (rig, _) = routeReplay()

      rig.seeks.pause(FIRST_AT)
      rig.seeks.frameDrawn()
      rig.runQueued()

      verify(exactly = 0) { rig.player.playWhenReady = true }
      rig.playing shouldBe false
    }

  @Test
  fun `a route replay whose frames stop coming starts the player`() =
    runTest {
      val (rig, _) = routeReplay()

      rig.seeks.framesStopped()
      rig.runQueued()

      rig.playing shouldBe true
    }

  @Test
  fun `a replay's frame shown after a scrub seek was handed over answers nothing`() =
    listOf(BEFORE_AT, HELD_AT, AFTER_AT).forEach { scrubBehindReplay(it) }

  private fun scrubBehindReplay(target: Duration) =
    runTest {
      val (rig, gate) = routeReplay()
      val posted = posts.getValue(gate)
      rig.scrubbing = true
      gate.admits(2) shouldBe true
      while (posted.isNotEmpty()) posted.removeFirst().run()
      gate.queued(REPLAY_NS)
      val replayed = gate.streamOf(REPLAY_NS)
      gate.wants(replayed) shouldBe true

      var landed: Duration? = null
      rig.seeks.seek(target, SeekAccuracy.Nearest, wrap = false) { landed = it }
      runCurrent()
      rig.runQueued()
      rig.drawn = FIRST_AT
      if (gate.wants(replayed)) rig.seeks.frameDrawn()
      rig.runQueued()
      runCurrent()

      landed shouldBe null
      rig.playing shouldBe false
      rig.pins.last() shouldBe target

      generateSequence(3) { it + 1 }.first { stream ->
        gate.admits(stream).also { while (posted.isNotEmpty()) posted.removeFirst().run() }
      }
      gate.queued(SCRUB_NS)
      rig.drawn = target
      if (gate.wants(gate.streamOf(SCRUB_NS))) rig.seeks.frameDrawn()
      rig.runQueued()
      runCurrent()

      landed shouldBe target
      rig.playing shouldBe true
      rig.pins.last() shouldBe target
    }

  private val posts = mutableMapOf<RouteSeekGate, ArrayDeque<Runnable>>()

  private fun TestScope.routeReplay(): Pair<HeldPinRig, RouteSeekGate> {
    val posted = ArrayDeque<Runnable>()
    val gate = RouteSeekGate(SeekHold(), { it.run() }) { posted += it }
    posts[gate] = posted
    val rig =
      HeldPinRig(this, playing = false, deferred = true, holdsLater = true, restsThroughReplay = true, gate = gate)
    var positionMs = FIRST_AT.inWholeMilliseconds
    every { rig.player.currentPosition } answers { positionMs }
    every { rig.player.seekTo(any<Long>()) } answers { positionMs = firstArg() }

    rig.seeks.resume(at = FIRST_AT, asked = rig.seeks.seeksAsked)
    runCurrent()
    rig.runQueued()
    verify(exactly = 0) { rig.player.seekTo(FIRST_AT.inWholeMilliseconds) }
    gate.admits(1) shouldBe false
    while (posted.isNotEmpty()) posted.removeFirst().run()
    rig.runQueued()
    rig.playing shouldBe false
    return rig to gate
  }

  @Test
  fun `a play on the route with no frame on a surface from where the player rests starts behind the nudge`() =
    runTest {
      val posted = ArrayDeque<Runnable>()
      val gate = RouteSeekGate(SeekHold(), { it.run() }) { posted += it }
      val rig =
        HeldPinRig(this, playing = false, deferred = true, holdsLater = true, restsThroughReplay = true, gate = gate)
      var positionMs = FIRST_AT.inWholeMilliseconds
      every { rig.player.currentPosition } answers { positionMs }
      every { rig.player.seekTo(any<Long>()) } answers { positionMs = firstArg() }
      rig.showsFrames = false
      val first = FIRST_AT.inWholeMilliseconds

      rig.seeks.resume(at = FIRST_AT, asked = rig.seeks.seeksAsked)
      runCurrent()
      rig.runQueued()

      rig.playing shouldBe false
      gate.admits(1)
      while (posted.isNotEmpty()) posted.removeFirst().run()
      verifyOrder {
        rig.player.seekTo(seekNudgeMs(first))
        rig.player.seekTo(first)
        rig.player.playWhenReady = true
      }
      rig.playing shouldBe true
    }

  @Test
  fun `a paused seek with no frame on a surface hands only the seek`() =
    runTest {
      val rig = HeldPinRig(this, playing = false, deferred = true)
      rig.showsFrames = false
      val after = AFTER_AT.inWholeMilliseconds

      rig.seeks.seek(AFTER_AT, SeekAccuracy.Exact, wrap = false) { }
      runCurrent()
      rig.runQueued()

      verify(exactly = 1) { rig.player.seekTo(after) }
      verify(exactly = 0) { rig.player.seekTo(seekNudgeMs(after)) }
    }

  @Test
  fun `a pause before the seek behind the nudge is handed leaves the route player paused`() =
    runTest {
      val posted = ArrayDeque<Runnable>()
      val gate = RouteSeekGate(SeekHold(), { it.run() }) { posted += it }
      val rig =
        HeldPinRig(this, playing = false, deferred = true, holdsLater = true, restsThroughReplay = true, gate = gate)
      var positionMs = FIRST_AT.inWholeMilliseconds
      every { rig.player.currentPosition } answers { positionMs }
      every { rig.player.seekTo(any<Long>()) } answers { positionMs = firstArg() }

      rig.seeks.resume(at = FIRST_AT, asked = rig.seeks.seeksAsked)
      runCurrent()
      rig.runQueued()
      rig.seeks.pause(FIRST_AT)
      gate.admits(1)
      while (posted.isNotEmpty()) posted.removeFirst().run()

      verify(exactly = 0) { rig.player.playWhenReady = true }
      rig.playing shouldBe false
    }

  @Test
  fun `a pause before the replay is handed over leaves the player paused`() =
    runTest {
      val rig = HeldPinRig(this, playing = false, deferred = true)

      rig.seeks.resume(at = HELD_AT, asked = rig.seeks.seeksAsked)
      rig.seeks.pause(HELD_AT)
      runCurrent()
      rig.runQueued()

      verify(exactly = 0) { rig.player.playWhenReady = true }
      rig.playing shouldBe false
    }

  @Test
  fun `a second play before the replay is handed over replays the sample once`() =
    runTest {
      val rig = HeldPinRig(this, playing = false, deferred = true)

      rig.seeks.resume(at = HELD_AT, asked = rig.seeks.seeksAsked)
      rig.seeks.resume(at = HELD_AT, asked = rig.seeks.seeksAsked)
      runCurrent()
      rig.runQueued()

      verify(exactly = 1) { rig.player.seekTo(FIRST_AT.inWholeMilliseconds) }
      verify(exactly = 1) { rig.player.playWhenReady = true }
    }

  @Test
  fun `a play after a pause before the first replay is handed over starts the player behind the seek back`() =
    runTest {
      val rig = HeldPinRig(this, playing = false, deferred = true)
      var playingAtSeekBack: Boolean? = null
      every { rig.player.seekTo(FIRST_AT.inWholeMilliseconds) } answers { playingAtSeekBack = rig.playing }

      rig.seeks.resume(at = HELD_AT, asked = rig.seeks.seeksAsked)
      runCurrent()
      rig.seeks.pause(HELD_AT)
      rig.seeks.resume(at = HELD_AT, asked = rig.seeks.seeksAsked)
      runCurrent()
      rig.runQueued()

      playingAtSeekBack shouldBe false
      rig.playing shouldBe true
    }

  @Test
  fun `a play during a seek back to a held slot starts the player with the pin let go of`() =
    runTest {
      val rig = HeldPinRig(this, playing = false, deferred = true, restingMs = HELD_AT.inWholeMilliseconds)
      rig.seeks.represent(surfaceLost = false)
      rig.runQueued()
      runCurrent()

      rig.seeks.resume(at = HELD_AT, asked = rig.seeks.seeksAsked)
      runCurrent()
      rig.runQueued()

      rig.playing shouldBe true
      rig.pins.last() shouldBe null
      rig.seeks.playedSinceSeek shouldBe true
    }

  @Test
  fun `a play during a scrub keeps the pin the scrub's seek set`() =
    runTest {
      val rig = HeldPinRig(this, playing = false, scrubbing = true, deferred = true, playbackDeferred = true)
      rig.seeks.seek(HELD_AT, SeekAccuracy.Nearest, wrap = false) { }
      runCurrent()
      rig.runQueued()
      rig.runPlayback()

      rig.seeks.resume(at = HELD_AT, asked = rig.seeks.seeksAsked)
      runCurrent()
      rig.runQueued()
      rig.runPlayback()
      rig.runQueued()

      rig.playing shouldBe true
      rig.pins.last() shouldBe HELD_AT
    }

  @Test
  fun `a play that finds a seek in flight starts the player without a replay`() =
    runTest {
      val rig = HeldPinRig(this, playing = false, deferred = true)

      rig.seeks.seek(AFTER_AT, SeekAccuracy.Exact, wrap = false) { }
      rig.seeks.resume(at = HELD_AT, asked = rig.seeks.seeksAsked)
      runCurrent()
      rig.runQueued()

      verify(exactly = 0) { rig.player.seekTo(FIRST_AT.inWholeMilliseconds) }
      rig.playing shouldBe true
    }

  @Test
  fun `a play taken by a new player is not started again by the replay`() =
    runTest {
      val rig = HeldPinRig(this, playing = false, deferred = true)

      rig.seeks.resume(at = HELD_AT, asked = rig.seeks.seeksAsked)
      rig.seeks.takePendingPlay() shouldBe true
      runCurrent()
      rig.runQueued()

      verify(exactly = 0) { rig.player.playWhenReady = true }
      rig.seeks.takePendingPlay() shouldBe false
    }

  private companion object {
    const val REPLAY_NS = 7_000_000_000L
    const val SCRUB_NS = 7_100_000_000L
    val BEFORE_AT = outputSlotTime(10, FrameRate.of(HeldPinRig.RATE))
  }
}
