package dev.jordond.filmstrip.player.internal

import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.video.AsyncFrame
import androidx.media3.common.video.Frame
import androidx.media3.common.video.FrameWriter
import com.google.common.collect.ImmutableMap
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verifyOrder
import kotlin.test.Test

@ExperimentalApi
class ScreenWriterTest {
  private val fresh = ArrayDeque(List(4) { frame(HIDDEN_NS) })

  private val written = mutableListOf<Frame>()

  private val shown = mutableListOf<Long>()

  private val output = RouteOutput()

  private val waiting = mutableSetOf<Long>()

  private val inner =
    mockk<FrameWriter>(relaxed = true).also {
      every { it.dequeueInputFrame(any(), any()) } answers { fresh.removeFirstOrNull()?.let { AsyncFrame(it, null) } }
      every { it.queueInputFrame(any(), any()) } answers { written += firstArg<Frame>() }
    }

  private val writer =
    ScreenWriter(inner, { contentUs, _, _ -> shown += contentUs }, output, { contentUs, displayNs ->
      displayNs ==
        HIDDEN_NS ||
        contentUs in waiting
    }) {
      false
    }

  private fun frame(
    displayTimeNs: Long,
    contentTimeUs: Long = displayTimeNs / 1_000,
  ): Frame =
    mockk<Frame>().also {
      every { it.metadata } returns ImmutableMap.of<String, Any>(Frame.KEY_DISPLAY_TIME_NS, displayTimeNs)
      every { it.contentTimeUs } returns contentTimeUs
    }

  private fun ScreenWriter.dequeue(): Frame? = dequeueInputFrame(Runnable::run) { }?.frame

  private fun ScreenWriter.hide(): Frame = checkNotNull(dequeue()).also { queueInputFrame(it, null) }

  @Test
  fun `a hidden frame is neither written nor reported and its buffer draws the next one`() {
    val hidden = writer.hide()

    written.shouldBeEmpty()
    shown.shouldBeEmpty()
    writer.dequeue() shouldBeSameInstanceAs hidden

    val target = frame(SHOWN_NS)
    writer.queueInputFrame(target, null)

    written shouldContainExactly listOf(target)
    shown shouldContainExactly listOf(SHOWN_NS / 1_000)
  }

  @Test
  fun `hidden frames drawn one after another share one buffer`() {
    val hidden = writer.hide()

    writer.hide() shouldBeSameInstanceAs hidden
    writer.hide() shouldBeSameInstanceAs hidden
    fresh.size shouldBe 3
  }

  @Test
  fun `a frame that waits is kept back with its repeats and its buffer draws the one after it`() {
    waiting += listOf(WAITING_US, WAITING_US + 1)
    writer.dequeue()
    val held = frame(SHOWN_NS, WAITING_US)
    writer.queueInputFrame(held, null)
    writer.dequeue() shouldBeSameInstanceAs held
    val repeat = frame(SHOWN_NS, WAITING_US + 1)
    writer.queueInputFrame(repeat, null)

    written.shouldBeEmpty()
    writer.dequeue() shouldBeSameInstanceAs repeat
    val next = frame(SHOWN_NS, WAITING_US + 2)
    writer.queueInputFrame(next, null)

    written shouldContainExactly listOf(next)
    shown shouldContainExactly listOf(WAITING_US + 2)
    fresh.size shouldBe 3
  }

  @Test
  fun `a buffer held through a change of output is handed back and another one drawn`() {
    val hidden = writer.hide()
    output.replaced()

    val next = writer.dequeue()

    written shouldContainExactly listOf(hidden)
    (next === hidden) shouldBe false
    shown.shouldBeEmpty()
  }

  @Test
  fun `a buffer held through a change of output waits for the writer to have another`() {
    writer.hide()
    fresh.clear()
    output.replaced()

    writer.dequeue().shouldBeNull()
  }

  @Test
  fun `a buffer held through a configure that changes nothing draws the next frame`() {
    writer.configure(FORMAT, USAGE)
    val hidden = writer.hide()

    writer.configure(FORMAT, USAGE)

    writer.dequeue() shouldBeSameInstanceAs hidden
    written.shouldBeEmpty()
  }

  @Test
  fun `a buffer held as the frames change format is handed back once the writer has let go of it`() {
    writer.configure(FORMAT, USAGE)
    val hidden = writer.hide()

    writer.configure(FORMAT.buildUpon().setWidth(320).build(), USAGE)

    verifyOrder {
      inner.configure(match { it.width == 320 }, USAGE)
      inner.queueInputFrame(hidden, any())
    }
    shown.shouldBeEmpty()
    (writer.dequeue() === hidden) shouldBe false
  }

  private companion object {
    const val HIDDEN_NS = 7_000_000_000L
    const val SHOWN_NS = 7_100_000_000L
    const val WAITING_US = 400_000L
    const val USAGE = 1L
    val FORMAT: Format =
      Format
        .Builder()
        .setWidth(640)
        .setHeight(360)
        .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
        .build()
  }
}
