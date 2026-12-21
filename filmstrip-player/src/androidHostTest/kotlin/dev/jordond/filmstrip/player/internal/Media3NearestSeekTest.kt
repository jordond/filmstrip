package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.FIRST_AT
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.HELD_AT
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.LATER_AT
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.RATE
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class Media3NearestSeekTest {
  @Test
  fun `a relaxed seek issues the landing the shared rule picked and completes on it`() =
    runTest {
      val rig = HeldPinRig(this, playing = false)
      rig.nearest = { NearestSeekLanding(LANDING, onKey = true) }
      val landed = mutableListOf<Duration>()

      rig.seeks.seek(HELD_AT, SeekAccuracy.Nearest, wrap = false) { landed += it }
      runCurrent()
      rig.seeks.frameDrawn()
      runCurrent()

      landed shouldBe listOf(LANDING)
      rig.seeks.lastAccuracy shouldBe SeekAccuracy.Nearest
    }

  @Test
  fun `the millisecond handed to the player is the key's own, floored`() =
    runTest {
      val rig = HeldPinRig(this, playing = false)
      rig.nearest = { NearestSeekLanding(LANDING, onKey = true, keyAt = KEY_AT) }

      rig.seeks.seek(HELD_AT, SeekAccuracy.Nearest, wrap = false) { }
      runCurrent()

      KEY_AT.inWholeMicroseconds % MICROS_PER_MS shouldNotBe 0L
      verify(exactly = 1) { rig.player.seekTo(KEY_AT.toMediaMs()) }
      verify(exactly = 0) { rig.player.seekTo(LANDING.toMediaMs()) }
      verify(exactly = 0) { rig.player.seekTo(LANDING.toMediaMs() + 1) }
      rig.reachAtSeek.last() shouldBe
        keySeekReach(KEY_AT.toMediaMs().milliseconds, KEY_AT) { from, to -> to - from }?.inWholeMicroseconds
    }

  @Test
  fun `the reach armed for a key on a slowed clip is the source the clip plays up to it`() =
    runTest {
      val rig = HeldPinRig(this, playing = false)
      val span = { from: Duration, to: Duration -> (to - from) / 2 }
      rig.nearest = { NearestSeekLanding(LANDING, onKey = true, keyAt = KEY_AT, sourceSpan = span) }

      rig.seeks.seek(HELD_AT, SeekAccuracy.Nearest, wrap = false) { }
      runCurrent()

      val mediaAt = KEY_AT.toMediaMs().milliseconds
      rig.reachAtSeek.last() shouldBe keySeekReach(mediaAt, KEY_AT, span)?.inWholeMicroseconds
      rig.reachAtSeek.last() shouldBe ((KEY_AT - mediaAt + KEY_REACH_SLACK) / 2).inWholeMicroseconds
    }

  @Test
  fun `an exact seek to the same slot still truncates`() =
    runTest {
      val rig = HeldPinRig(this, playing = false)

      rig.seeks.seek(LANDING, SeekAccuracy.Exact, wrap = false) { }
      runCurrent()

      verify(exactly = 1) { rig.player.seekTo(LANDING.toMediaMs()) }
    }

  @Test
  fun `a slow read with a relaxed seek asked after each landing still issues every landing`() =
    runTest {
      val rig = HeldPinRig(this, playing = false)
      val landings = listOf(LANDING, LANDING + SLOT_STEP, LANDING + SLOT_STEP * 2)
      val landed = mutableListOf<Duration>()

      for (landing in landings) {
        val read = CompletableDeferred<Unit>()
        rig.nearest = {
          read.await()
          NearestSeekLanding(landing, onKey = true)
        }
        rig.seeks.seek(HELD_AT, SeekAccuracy.Nearest, wrap = false) { landed += it }
        runCurrent()
        verify(exactly = 0) { rig.player.seekTo(landing.toMediaMs()) }
        read.complete(Unit)
        runCurrent()
        rig.seeks.frameDrawn()
        runCurrent()
      }

      landed shouldBe landings
    }

  @Test
  fun `a represent during a read drops the read`() =
    runTest {
      val rig = HeldPinRig(this, playing = false)
      val read = CompletableDeferred<Unit>()
      rig.nearest = {
        read.await()
        NearestSeekLanding(LANDING, onKey = true)
      }

      rig.seeks.seek(HELD_AT, SeekAccuracy.Nearest, wrap = false) { }
      runCurrent()
      rig.seeks.represent(surfaceLost = false)
      runCurrent()
      read.complete(Unit)
      runCurrent()

      verify(exactly = 0) { rig.player.seekTo(LANDING.toMediaMs()) }
    }

  @Test
  fun `a target already in the key's own off grid slot seeks at the key's floored millisecond`() =
    runTest {
      val rig = HeldPinRig(this, playing = false)
      val target = LANDING + 5.milliseconds
      val composition =
        nearestComposition(FrameRate.of(RATE), listOf(nearestClip(Duration.ZERO, 10.seconds, Duration.ZERO)))
      rig.nearest = { composition.nearestSeekLanding(it) { _, _ -> SyncNeighbours(before = LANDING, after = null) } }

      rig.seeks.seek(target, SeekAccuracy.Nearest, wrap = false) { }
      runCurrent()

      composition.seekLandingOf(target) shouldBe LANDING
      verify(exactly = 1) { rig.player.seekTo(LANDING.toMediaMs()) }
      verify(exactly = 0) { rig.player.seekTo(LANDING.toMediaMs() + 1) }
    }

  @Test
  fun `a key in a repeat slot seeks to the floored first slot its sample is written on`() =
    runTest {
      val rig = HeldPinRig(this, playing = false)
      rig.nearest = { NearestSeekLanding(LATER_AT, onKey = true, keyAt = LATER_AT) }

      rig.seeks.seek(LATER_AT, SeekAccuracy.Nearest, wrap = false) { }
      runCurrent()

      FIRST_AT.inWholeMicroseconds % MICROS_PER_MS shouldNotBe 0L
      verify(exactly = 1) { rig.player.seekTo(FIRST_AT.toMediaMs()) }
      verify(exactly = 0) { rig.player.seekTo(LATER_AT.toMediaMs()) }
    }

  @Test
  fun `a key read that never answers lands exactly once the deadline passes`() =
    runTest {
      val rig = HeldPinRig(this, playing = false)
      val target = LANDING + 5.milliseconds
      val composition =
        nearestComposition(FrameRate.of(RATE), listOf(nearestClip(Duration.ZERO, 10.seconds, Duration.ZERO)))
      rig.nearest = { composition.nearestSeekLanding(it) { _, _ -> awaitCancellation() } }
      val landed = mutableListOf<Duration>()

      rig.seeks.seek(target, SeekAccuracy.Nearest, wrap = false) { landed += it }
      advanceTimeBy(NEAREST_KEY_READ_DEADLINE - 1.milliseconds)
      runCurrent()
      verify(exactly = 0) { rig.player.seekTo(any<Long>()) }

      advanceTimeBy(2.milliseconds)
      runCurrent()
      rig.seeks.frameDrawn()
      runCurrent()

      verify(exactly = 1) { rig.player.seekTo(LANDING.toMediaMs()) }
      landed shouldBe listOf(LANDING)
    }

  private companion object {
    val LANDING: Duration = outputSlotTime(41, FrameRate.of(RATE))
    val SLOT_STEP: Duration = outputSlotTime(1, FrameRate.of(RATE))
    val KEY_AT: Duration = LANDING - 7.milliseconds
    const val MICROS_PER_MS = 1000L
  }
}
