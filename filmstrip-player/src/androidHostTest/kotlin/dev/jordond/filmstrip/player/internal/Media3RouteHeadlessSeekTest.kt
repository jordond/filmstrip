package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.media3.internal.preview.SeekHold
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.AFTER_AT
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.FIRST_AT
import dev.jordond.filmstrip.player.internal.HeldPinRig.Companion.INTO_SLOT
import io.kotest.matchers.shouldBe
import io.mockk.every
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Media3RouteHeadlessSeekTest {
  private val posted = ArrayDeque<Runnable>()

  private val gate = RouteSeekGate(SeekHold(), { it.run() }) { posted += it }

  private val handed = mutableListOf<Long>()

  private var positionMs = FIRST_AT.inWholeMilliseconds

  private fun TestScope.routeRig(): HeldPinRig =
    HeldPinRig(this, playing = false, deferred = true, gate = gate).also { rig ->
      rig.showsFrames = false
      every { rig.player.currentPosition } answers { positionMs }
      every { rig.player.seekTo(any<Long>()) } answers {
        handed += firstArg<Long>()
        positionMs = firstArg()
      }
    }

  private fun frameOf(stream: Int) {
    gate.admits(stream)
    while (posted.isNotEmpty()) posted.removeFirst().run()
  }

  @Test
  fun `seeks with no frame on a surface reach the route player one at a time`() =
    runTest {
      val rig = routeRig()

      rig.seeks.seek(AFTER_AT, SeekAccuracy.Exact, wrap = false) { }
      runCurrent()
      rig.runQueued()
      rig.seeks.seek(FIRST_AT, SeekAccuracy.Exact, wrap = false) { }
      runCurrent()
      rig.runQueued()

      handed shouldBe listOf(AFTER_AT.inWholeMilliseconds)
      frameOf(stream = 1)
      handed shouldBe listOf(AFTER_AT.inWholeMilliseconds, FIRST_AT.inWholeMilliseconds)
    }

  @Test
  fun `a second seek with no frame on a surface to the slot the route player rests on completes at once`() =
    runTest {
      val rig = routeRig()
      var completed = 0
      rig.seeks.seek(AFTER_AT, SeekAccuracy.Exact, wrap = false) { }
      runCurrent()
      rig.runQueued()
      frameOf(stream = 1)

      rig.seeks.seek(AFTER_AT + INTO_SLOT, SeekAccuracy.Exact, wrap = false) { completed++ }
      runCurrent()
      rig.runQueued()
      runCurrent()

      handed shouldBe listOf(AFTER_AT.inWholeMilliseconds)
      completed shouldBe 1
    }

  @Test
  fun `a seek with no frame on a surface to where the route player rests goes through the nudge`() =
    runTest {
      val rig = routeRig()
      positionMs = AFTER_AT.inWholeMilliseconds
      val after = AFTER_AT.inWholeMilliseconds

      rig.seeks.seek(AFTER_AT, SeekAccuracy.Exact, wrap = false) { }
      runCurrent()
      rig.runQueued()

      handed shouldBe listOf(seekNudgeMs(after))
      rig.seeks.landsOn(seekNudgeMs(after)) shouldBe false
      frameOf(stream = 1)
      handed shouldBe listOf(seekNudgeMs(after), after)
    }
}
