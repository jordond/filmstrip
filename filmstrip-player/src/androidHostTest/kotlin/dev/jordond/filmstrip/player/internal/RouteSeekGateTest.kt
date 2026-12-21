package dev.jordond.filmstrip.player.internal

import androidx.media3.common.Player
import dev.jordond.filmstrip.media3.internal.preview.SeekHold
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertFailsWith

class RouteSeekGateTest {
  private val posted = ArrayDeque<Runnable>()

  private val hold = SeekHold()

  private val playback = ArrayDeque<Runnable>()

  private val heldAtSeek = mutableListOf<Boolean>()

  private val gate = RouteSeekGate(hold, { playback += it }) { posted += it }

  private val handed = mutableListOf<Long>()

  private var positionMs = RESTING_MS

  private val player =
    mockk<Player>().also {
      every { it.currentPosition } answers { positionMs }
      every { it.playbackState } returns Player.STATE_READY
      every { it.isPlaying } returns false
      every { it.seekTo(any<Long>()) } answers {
        heldAtSeek += hold.held
        handed += firstArg<Long>()
        positionMs = firstArg()
      }
    }

  private fun runPosted() {
    while (posted.isNotEmpty()) posted.removeFirst().run()
  }

  private fun frameOf(stream: Int): Boolean = gate.admits(stream).also { runPosted() }

  @Test
  fun `a seek holds the sources before media3 hears it and lets go behind it on the playback thread`() {
    gate.seekTo(player, TARGET_MS)

    heldAtSeek shouldBe listOf(true)
    hold.held shouldBe true
    playback.removeFirst().run()
    hold.held shouldBe false
    playback shouldBe emptyList()
  }

  @Test
  fun `a seek media3 throws on still lets go of the sources`() {
    every { player.seekTo(any<Long>()) } throws IllegalStateException("released")

    assertFailsWith<IllegalStateException> { gate.seekTo(player, TARGET_MS) }

    hold.held shouldBe true
    playback.removeFirst().run()
    hold.held shouldBe false
  }

  @Test
  fun `a seek to where the player rests is skipped and holds nothing`() {
    gate.seekTo(player, RESTING_MS)

    handed shouldBe emptyList()
    hold.held shouldBe false
    playback shouldBe emptyList()
  }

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
  fun `a seek through references hands each one before the seek and shows only the seek's frames`() {
    gate.seekTo(player, TARGET_MS, listOf(FIRST_MS, SECOND_MS))

    handed shouldBe listOf(FIRST_MS)
    frameOf(stream = 1) shouldBe true
    gate.queued(RESTING_NS)
    handed shouldBe listOf(FIRST_MS, SECOND_MS)
    frameOf(stream = 2) shouldBe true
    gate.queued(LATER_NS)
    handed shouldBe listOf(FIRST_MS, SECOND_MS, TARGET_MS)
    frameOf(stream = 3) shouldBe true
    gate.queued(TARGET_NS)

    gate.hides(RESTING_NS) shouldBe true
    gate.hides(LATER_NS) shouldBe true
    gate.hides(TARGET_NS) shouldBe false
    gate.wants(gate.streamOf(LATER_NS)) shouldBe false
    gate.wants(gate.streamOf(TARGET_NS)) shouldBe true
  }

  @Test
  fun `a seek through a reference wants its own frames before the reference is handed`() {
    frameOf(stream = 0) shouldBe true
    gate.queued(RESTING_NS)

    var wanted = true
    gate.seekTo(player, TARGET_MS, listOf(FIRST_MS), onWanted = {
      wanted = gate.wants(gate.streamOf(RESTING_NS))
      handed shouldBe emptyList()
    })

    wanted shouldBe false
    gate.hides(RESTING_NS) shouldBe false
    frameOf(stream = 0) shouldBe false
  }

  @Test
  fun `a seek through a reference to where the player rests is still handed`() {
    gate.seekTo(player, RESTING_MS, listOf(FIRST_MS))

    frameOf(stream = 1) shouldBe true
    handed shouldBe listOf(FIRST_MS, RESTING_MS)
    frameOf(stream = 2) shouldBe true
  }

  @Test
  fun `a reference where the player rests goes through the nudge`() {
    gate.seekTo(player, TARGET_MS, listOf(RESTING_MS))

    frameOf(stream = 1) shouldBe false
    frameOf(stream = 2) shouldBe true
    frameOf(stream = 3) shouldBe true
    handed shouldBe listOf(seekNudgeMs(RESTING_MS), RESTING_MS, TARGET_MS)
  }

  @Test
  fun `a seek asked behind a reference drops the seek that reference was for`() {
    gate.seekTo(player, TARGET_MS, listOf(FIRST_MS, SECOND_MS))
    gate.seekTo(player, LATER_MS)

    frameOf(stream = 1) shouldBe false
    frameOf(stream = 2) shouldBe true
    handed shouldBe listOf(FIRST_MS, LATER_MS)
  }

  @Test
  fun `a reference drawn after a seek took its place stays hidden`() {
    gate.seekTo(player, TARGET_MS, listOf(FIRST_MS))
    frameOf(stream = 1) shouldBe true
    gate.queued(RESTING_NS)

    gate.seekTo(player, LATER_MS)

    gate.hides(RESTING_NS) shouldBe true
  }

  @Test
  fun `a seek through references waits for the seek ahead of it`() {
    gate.seekTo(player, FIRST_MS)
    gate.seekTo(player, TARGET_MS, listOf(SECOND_MS))

    frameOf(stream = 1) shouldBe false
    frameOf(stream = 2) shouldBe true
    frameOf(stream = 3) shouldBe true
    handed shouldBe listOf(FIRST_MS, SECOND_MS, TARGET_MS)
  }

  @Test
  fun `a play behind a seek through references starts once the seek is handed`() {
    var started = 0
    gate.seekTo(player, TARGET_MS, listOf(FIRST_MS)) { started++ }

    started shouldBe 0
    frameOf(stream = 1)

    started shouldBe 1
    handed.last() shouldBe TARGET_MS
  }

  @Test
  fun `a new composition drops the references that were waiting and hides nothing`() {
    gate.seekTo(player, TARGET_MS, listOf(FIRST_MS, SECOND_MS))

    gate.reset()

    frameOf(stream = 1) shouldBe true
    gate.queued(TARGET_NS)
    gate.hides(TARGET_NS) shouldBe false
    handed shouldBe listOf(FIRST_MS)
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
    val onPlayback: (Runnable) -> Unit = { playbackQueue += it }
    val ordered =
      RouteSeekGate(SeekHold(), onPlayback, post = behindMedia3Release(onPlayback) { applicationQueue += it })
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
    const val SECOND_MS = 1_100L
    const val TARGET_MS = 1_200L
    const val LATER_MS = 1_400L
    const val RESTING_NS = 7_000_000_000L
    const val TARGET_NS = 7_100_000_000L
    const val LATER_NS = 7_200_000_000L
  }
}
