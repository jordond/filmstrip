package dev.jordond.filmstrip.player.internal

import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.video.AsyncFrame
import androidx.media3.common.video.Frame
import androidx.media3.common.video.FrameProcessor
import androidx.media3.common.video.FrameWriter
import androidx.media3.effect.DefaultGlFrameProcessor.KEY_FRAME_DISCONTINUITY_NUMBER
import com.google.common.collect.ImmutableMap
import dev.jordond.filmstrip.media3.internal.preview.SeekHold
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test

@ExperimentalApi
class GatedFrameProcessorTest {
  private val processed = mutableListOf<Frame>()

  private val queued = mutableListOf<List<AsyncFrame>>()

  private var whileQueuing: (List<AsyncFrame>) -> Boolean = { false }

  private val inner =
    mockk<FrameProcessor>(relaxed = true).also {
      every { it.queue(any()) } answers {
        queued += firstArg<List<AsyncFrame>>()
        whileQueuing(firstArg())
      }
    }

  private val listener =
    mockk<FrameProcessor.Listener>(relaxed = true).also {
      every { it.onFrameProcessed(any(), any()) } answers { processed += firstArg<Frame>() }
    }

  private var drawsToSurface = false

  private val output = mockk<FrameWriter>(relaxed = true)

  private val gate = RouteSeekGate(SeekHold(), { it.run() }) { it.run() }

  private val streams = mutableListOf<Int>()

  private val processor =
    GatedFrameProcessor(inner, gate, Runnable::run, listener, output, { drawsToSurface }) { streams += it }

  private fun packet(stream: Int): List<AsyncFrame> =
    List(2) { index ->
      val frame = mockk<Frame>()
      every { frame.metadata } returns
        ImmutableMap.of<String, Any>(KEY_FRAME_DISCONTINUITY_NUMBER, stream, Frame.KEY_DISPLAY_TIME_NS, RELEASED_NS)
      every { frame.contentTimeUs } returns FRAME_US + index
      AsyncFrame(frame, null)
    }

  private fun restingPlayer(): Player =
    mockk<Player>(relaxed = true).also {
      every { it.currentPosition } returns 0L
      every { it.playbackState } returns Player.STATE_READY
    }

  @Test
  fun `a route with no surface to draw on hands every frame back as processed`() {
    val frames = packet(stream = 1)

    processor.queue(frames) shouldBe true

    queued shouldBe emptyList()
    processed shouldContainExactly frames.map { it.frame }
  }

  @Test
  fun `a route with no surface hands the seek waiting behind a frame`() {
    val handed = mutableListOf<Long>()
    val player =
      mockk<Player>().also {
        every { it.currentPosition } returns 0L
        every { it.playbackState } returns Player.STATE_READY
        every { it.isPlaying } returns false
        every { it.seekTo(any<Long>()) } answers { handed += firstArg<Long>() }
      }
    gate.seekTo(player, FIRST_MS)
    gate.seekTo(player, LATER_MS)

    processor.queue(packet(stream = 1))

    handed shouldContainExactly listOf(FIRST_MS, LATER_MS)
  }

  @Test
  fun `each stream is told once as its first frame goes to the processor`() {
    drawsToSurface = true

    processor.queue(packet(stream = 1))
    processor.queue(packet(stream = 1))
    processor.queue(packet(stream = 2))

    streams shouldContainExactly listOf(1, 2)
  }

  @Test
  fun `a stream whose frames never reach the processor is not told`() {
    processor.queue(packet(stream = 1))

    streams shouldBe emptyList()
  }

  @Test
  fun `a route that gains a surface queues its frames from then on`() {
    processor.queue(packet(stream = 1))
    drawsToSurface = true
    val frames = packet(stream = 1)

    processor.queue(frames) shouldBe false

    queued shouldContainExactly listOf(frames)
    verify(exactly = 2) { listener.onFrameProcessed(any(), any()) }
  }

  @Test
  fun `a frame drawn before its queue call returns is judged by the stream it was queued on`() {
    drawsToSurface = true
    val drawn = mutableListOf<Boolean>()
    whileQueuing = {
      gate.seekTo(restingPlayer(), LATER_MS)
      drawn += gate.wants(gate.streamOf(RELEASED_NS))
      true
    }

    processor.queue(packet(stream = 1)) shouldBe true

    drawn shouldContainExactly listOf(false)
  }

  @Test
  fun `a frame opens its stream until one of that stream reached the screen`() {
    drawsToSurface = true
    whileQueuing = { true }

    processor.queue(packet(stream = 1))
    gate.opensStream(RELEASED_NS) shouldBe true
    gate.streamOf(RELEASED_NS)
    processor.queue(packet(stream = 1))
    gate.opensStream(RELEASED_NS) shouldBe false

    gate.seekTo(restingPlayer(), LATER_MS)
    processor.queue(packet(stream = 2))
    gate.opensStream(RELEASED_NS) shouldBe true
  }

  @Test
  fun `frames the processor refuses are not left waiting to be drawn`() {
    drawsToSurface = true
    processor.queue(packet(stream = 1)) shouldBe false

    gate.wants(gate.streamOf(RELEASED_NS)) shouldBe false
  }

  @Test
  fun `a route with no surface ends its stream at the writer`() {
    processor.signalEndOfStream()

    verify(exactly = 1) { output.signalEndOfStream() }
    verify(exactly = 0) { inner.signalEndOfStream() }
  }

  @Test
  fun `a route with a surface ends its stream through the processor`() {
    drawsToSurface = true

    processor.signalEndOfStream()

    verify(exactly = 1) { inner.signalEndOfStream() }
    verify(exactly = 0) { output.signalEndOfStream() }
  }

  private companion object {
    const val FIRST_MS = 1_000L
    const val LATER_MS = 1_400L
    const val FRAME_US = 40_000L
    const val RELEASED_NS = 7_000_000_000L
  }
}
