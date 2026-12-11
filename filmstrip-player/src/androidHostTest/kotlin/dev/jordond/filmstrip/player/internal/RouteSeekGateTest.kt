package dev.jordond.filmstrip.player.internal

import androidx.media3.common.Player
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test

class RouteSeekGateTest {
  private val posted = ArrayDeque<Runnable>()

  private val gate = RouteSeekGate { posted += it }

  private val handed = mutableListOf<Long>()

  private var positionMs = RESTING_MS

  private val player =
    mockk<Player>().also {
      every { it.currentPosition } answers { positionMs }
      every { it.playbackState } returns Player.STATE_READY
      every { it.isPlaying } returns false
      every { it.seekTo(any<Long>()) } answers {
        handed += firstArg<Long>()
        positionMs = firstArg()
      }
    }

  private fun runPosted() {
    while (posted.isNotEmpty()) posted.removeFirst().run()
  }

  private fun frameOf(stream: Int): Boolean = gate.admits(stream).also { runPosted() }

  @Test
  fun `a nudge and the seek behind it show only the seek's frames`() {
    frameOf(stream = 0) shouldBe true

    gate.seekTo(player, seekNudgeMs(TARGET_MS))
    gate.seekTo(player, TARGET_MS)

    handed shouldBe listOf(seekNudgeMs(TARGET_MS))
    frameOf(stream = 1) shouldBe false
    handed shouldBe listOf(seekNudgeMs(TARGET_MS), TARGET_MS)
    frameOf(stream = 1) shouldBe false
    frameOf(stream = 2) shouldBe true
    frameOf(stream = 2) shouldBe true
  }

  @Test
  fun `a frame queued before a seek and drawn after it is not the seek's`() {
    frameOf(stream = 0) shouldBe true
    gate.queued(RESTING_NS)
    gate.seekTo(player, TARGET_MS)
    frameOf(stream = 1) shouldBe true
    gate.queued(TARGET_NS)

    gate.wants(gate.streamOf(RESTING_NS)) shouldBe false
    gate.wants(gate.streamOf(TARGET_NS)) shouldBe true
  }

  @Test
  fun `a frame drawn again is still the seek's`() {
    gate.seekTo(player, TARGET_MS)
    frameOf(stream = 1) shouldBe true
    gate.queued(TARGET_NS)

    gate.wants(gate.streamOf(TARGET_NS)) shouldBe true
    gate.wants(gate.streamOf(TARGET_NS)) shouldBe true
  }

  @Test
  fun `a frame drawn while no seek is asked is the standing stream's`() {
    frameOf(stream = 0) shouldBe true
    gate.queued(RESTING_NS)
    gate.queued(TARGET_NS)

    gate.wants(gate.streamOf(RESTING_NS)) shouldBe true
    gate.wants(gate.streamOf(TARGET_NS)) shouldBe true
  }

  @Test
  fun `a later slot of a sample queued before a seek and drawn after it is not the seek's`() {
    frameOf(stream = 0) shouldBe true
    gate.queued(RESTING_NS)
    gate.wants(gate.streamOf(RESTING_NS)) shouldBe true
    gate.seekTo(player, TARGET_MS)

    gate.wants(gate.streamOf(RESTING_NS)) shouldBe false
  }

  @Test
  fun `a frame nothing queued is not the seek's`() {
    gate.seekTo(player, TARGET_MS)
    frameOf(stream = 1) shouldBe true
    gate.queued(TARGET_NS)

    gate.wants(gate.streamOf(RESTING_NS)) shouldBe false
    gate.wants(gate.streamOf(TARGET_NS)) shouldBe true
  }

  @Test
  fun `every slot of a sample queued after a seek is the seek's`() {
    gate.seekTo(player, TARGET_MS)
    frameOf(stream = 1) shouldBe true
    gate.queued(TARGET_NS)
    gate.queued(LATER_NS)

    List(3) { gate.wants(gate.streamOf(TARGET_NS)) } shouldBe listOf(true, true, true)
    gate.wants(gate.streamOf(LATER_NS)) shouldBe true
  }

  @Test
  fun `a frame drawn before a seek and shown after it is not the seek's`() {
    gate.seekTo(player, FIRST_MS)
    frameOf(stream = 1) shouldBe true
    gate.queued(RESTING_NS)
    val drawn = gate.streamOf(RESTING_NS)
    gate.wants(drawn) shouldBe true

    var wanted = true
    gate.seekTo(player, TARGET_MS, onWanted = {
      wanted = gate.wants(drawn)
      handed shouldBe listOf(FIRST_MS)
    })

    wanted shouldBe false
    gate.wants(drawn) shouldBe false
    frameOf(stream = 2) shouldBe true
    gate.queued(TARGET_NS)
    gate.wants(gate.streamOf(TARGET_NS)) shouldBe true
  }

  @Test
  fun `a seek to where the player rests is answered by the frames already coming`() {
    gate.seekTo(player, TARGET_MS)
    frameOf(stream = 1) shouldBe true
    gate.queued(TARGET_NS)
    val drawn = gate.streamOf(TARGET_NS)

    var wanted = false
    gate.seekTo(player, TARGET_MS, onWanted = { wanted = gate.wants(drawn) })

    wanted shouldBe true
    gate.wants(drawn) shouldBe true
  }

  @Test
  fun `frames already coming are dropped once a seek is asked`() {
    frameOf(stream = 0) shouldBe true

    gate.seekTo(player, TARGET_MS)

    frameOf(stream = 0) shouldBe false
    frameOf(stream = 1) shouldBe true
  }

  @Test
  fun `a seek replaced by another before media3 takes it is never handed`() {
    gate.seekTo(player, FIRST_MS)
    gate.seekTo(player, TARGET_MS)
    gate.seekTo(player, LATER_MS)

    frameOf(stream = 1) shouldBe false

    handed shouldBe listOf(FIRST_MS, LATER_MS)
    frameOf(stream = 2) shouldBe true
  }

  @Test
  fun `a play behind a waiting seek starts once that seek is handed`() {
    var started = 0
    gate.seekTo(player, seekNudgeMs(TARGET_MS))
    gate.seekTo(player, TARGET_MS) { started++ }

    started shouldBe 0
    frameOf(stream = 1)

    started shouldBe 1
    handed.last() shouldBe TARGET_MS
  }

  @Test
  fun `a play behind a seek replaced before it was handed still starts`() {
    var started = 0
    gate.seekTo(player, FIRST_MS)
    gate.seekTo(player, TARGET_MS) { started++ }
    gate.seekTo(player, LATER_MS)

    frameOf(stream = 1)

    started shouldBe 1
    handed shouldBe listOf(FIRST_MS, LATER_MS)
  }

  @Test
  fun `a seek to where the player rests is not handed and its frames stay on screen`() {
    var started = 0
    frameOf(stream = 0) shouldBe true

    gate.seekTo(player, RESTING_MS) { started++ }

    handed shouldBe emptyList()
    started shouldBe 1
    frameOf(stream = 0) shouldBe true
  }

  @Test
  fun `a waiting seek to where the stream ahead of it rests goes through the nudge`() {
    gate.seekTo(player, TARGET_MS)
    gate.seekTo(player, LATER_MS)
    gate.seekTo(player, TARGET_MS)

    frameOf(stream = 1) shouldBe false
    handed shouldBe listOf(TARGET_MS, seekNudgeMs(TARGET_MS))
    frameOf(stream = 2) shouldBe false
    handed shouldBe listOf(TARGET_MS, seekNudgeMs(TARGET_MS), TARGET_MS)
    frameOf(stream = 3) shouldBe true
  }

  @Test
  fun `a new composition shows the stream it starts and drops what was waiting`() {
    gate.seekTo(player, FIRST_MS)
    gate.seekTo(player, TARGET_MS)

    gate.reset()

    frameOf(stream = 1) shouldBe true
    handed shouldBe listOf(FIRST_MS)
  }

  @Test
  fun `a seek waiting on the gate reaches media3 only once media3 stops waiting on the frame before it`() {
    val playbackQueue = ArrayDeque<Runnable>()
    val applicationQueue = ArrayDeque<Runnable>()
    val ordered = RouteSeekGate(behindMedia3Release({ playbackQueue += it }, { applicationQueue += it }))
    val media3 = HoldingCompositionPlayer()
    ordered.seekTo(media3.player, FIRST_MS)
    ordered.seekTo(media3.player, TARGET_MS)

    ordered.admits(1)
    applicationQueue += Runnable { media3.frameProcessed() }
    while (playbackQueue.isNotEmpty() || applicationQueue.isNotEmpty()) {
      while (playbackQueue.isNotEmpty()) playbackQueue.removeFirst().run()
      while (applicationQueue.isNotEmpty()) applicationQueue.removeFirst().run()
    }

    media3.held shouldBe emptyList()
    media3.handled shouldBe listOf(FIRST_MS, TARGET_MS)
    media3.player.currentPosition shouldBe TARGET_MS
  }

  private class HoldingCompositionPlayer {
    val handled = mutableListOf<Long>()
    val held = mutableListOf<Long>()
    private var waiting = false
    private var positionMs = RESTING_MS
    private var pendingMs: Long? = null

    val player =
      mockk<Player>().also {
        every { it.currentPosition } answers { positionMs }
        every { it.playbackState } returns Player.STATE_READY
        every { it.isPlaying } returns false
        every { it.seekTo(any<Long>()) } answers { handle(firstArg()) }
      }

    fun frameProcessed() {
      waiting = false
      pendingMs?.let {
        pendingMs = null
        handle(it)
      }
    }

    private fun handle(seekMs: Long) {
      if (waiting) {
        held += seekMs
        pendingMs = seekMs
        return
      }
      waiting = true
      handled += seekMs
      positionMs = seekMs
    }
  }

  private companion object {
    const val RESTING_MS = 500L
    const val FIRST_MS = 1_000L
    const val TARGET_MS = 1_200L
    const val LATER_MS = 1_400L
    const val RESTING_NS = 7_000_000_000L
    const val TARGET_NS = 7_100_000_000L
    const val LATER_NS = 7_200_000_000L
  }
}
