package androidx.media3.effect

import androidx.annotation.OptIn
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.video.AsyncFrame
import androidx.media3.common.video.Frame
import androidx.media3.common.video.FrameProcessor
import com.google.common.collect.ImmutableMap
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test

@OptIn(markerClass = [ExperimentalApi::class])
class ItemSwitchDrainTest {
  private var wakeups = 0
  private var accepts = true
  private val queued = mutableListOf<List<AsyncFrame>>()
  private val handedOn = mutableListOf<GlTextureFrame>()
  private val listener =
    mockk<FrameProcessor.Listener>(relaxed = true).also { every { it.onWakeup() } answers { wakeups++ } }
  private val inner =
    object : FrameProcessor {
      override fun queue(frames: List<AsyncFrame>): Boolean = accepts && queued.add(frames)

      override fun signalEndOfStream() = Unit

      override fun close() = Unit
    }
  private val drain = ItemSwitchDrain(Runnable::run, listener)
  private val processor = drain.gate(inner)
  private val compositor =
    drain
      .compositors { _, _, _, _, _ -> HandingOnCompositor() }
      .create(mockk(relaxed = true), mockk(relaxed = true), {}, Runnable::run, mockk(relaxed = true))

  @Test
  fun `a packet that keeps every lane on its item goes in while earlier packets are still in flight`() {
    processor.queue(packet(FIRST, SECOND)) shouldBe true
    processor.queue(packet(FIRST, SECOND)) shouldBe true

    queued.size shouldBe 2
  }

  @Test
  fun `a packet that moves a lane to its next item waits until every earlier packet is composited`() {
    processor.queue(packet(FIRST, SECOND)) shouldBe true
    processor.queue(packet(FIRST, SECOND)) shouldBe true

    processor.queue(packet(THIRD, SECOND)) shouldBe false
    composite()
    wakeups shouldBe 0
    composite()

    wakeups shouldBe 1
    processor.queue(packet(THIRD, SECOND)) shouldBe true
  }

  @Test
  fun `a packet after the earlier ones are composited moves to its next item at once`() {
    processor.queue(packet(FIRST, SECOND)) shouldBe true
    composite()

    processor.queue(packet(FIRST, THIRD)) shouldBe true
    wakeups shouldBe 0
  }

  @Test
  fun `a lone frame the compositor hands on counts once it is released downstream`() {
    processor.queue(packet(FIRST)) shouldBe true
    compositor.queue(listOf(textureFrame()), Runnable::run) {} shouldBe true

    processor.queue(packet(SECOND)) shouldBe false
    wakeups shouldBe 0
    handedOn.single().release(null)

    wakeups shouldBe 1
    processor.queue(packet(SECOND)) shouldBe true
  }

  @Test
  fun `a packet the processor refuses is not counted as in flight`() {
    accepts = false
    processor.queue(packet(FIRST, SECOND)) shouldBe false
    accepts = true

    processor.queue(packet(FIRST, SECOND)) shouldBe true
    composite()
    processor.queue(packet(THIRD, SECOND)) shouldBe true
  }

  @Test
  fun `frames that carry no item effects never wait`() {
    processor.queue(packet(null, null)) shouldBe true
    processor.queue(packet(null, null)) shouldBe true

    queued.size shouldBe 2
  }

  private fun composite() {
    compositor.queue(listOf(textureFrame(), textureFrame()), Runnable::run) {} shouldBe true
  }

  private fun packet(vararg effects: List<Any>?): List<AsyncFrame> =
    effects.mapIndexed { sequence, items ->
      val frame = mockk<Frame>()
      every { frame.metadata } returns
        if (items == null) {
          ImmutableMap.of(DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX, sequence)
        } else {
          ImmutableMap.of(
            DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX,
            sequence,
            DefaultGlFrameProcessor.KEY_ITEM_EFFECTS,
            items,
          )
        }
      AsyncFrame(frame, null)
    }

  private fun textureFrame(): GlTextureFrame = GlTextureFrame.Builder(TEXTURE, Runnable::run) {}.build()

  private inner class HandingOnCompositor : GlTextureFrameCompositor {
    override fun queue(
      frames: List<GlTextureFrame>,
      listenerExecutor: java.util.concurrent.Executor,
      wakeupListener: Runnable,
    ): Boolean {
      frames.singleOrNull()?.let(handedOn::add)
      return true
    }

    override fun signalEndOfStream() = Unit

    override fun close() = Unit
  }

  private companion object {
    val FIRST = listOf<Any>("first")
    val SECOND = listOf<Any>("second")
    val THIRD = listOf<Any>("third")
    val TEXTURE = GlTextureInfo(7, -1, -1, 640, 360)
  }
}
