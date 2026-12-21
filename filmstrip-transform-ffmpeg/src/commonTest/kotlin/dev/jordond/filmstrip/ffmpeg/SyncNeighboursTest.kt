package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.probe.KeyWindows
import dev.jordond.filmstrip.ffmpeg.internal.probe.neighboursAmong
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseKeyPackets
import dev.jordond.filmstrip.ffmpeg.internal.probe.syncNeighboursArguments
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.transform.internal.KeyAsk
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

private val BFRAME_LISTING =
  """
  1.000000,K__
  1.066667,___
  1.033333,___
  1.166667,___
  1.100000,___
  1.133333,___
  1.966667,___
  1.900000,___
  2.000000,K__
  2.066667,___
  2.033333,___
  """.trimIndent()

class SyncNeighboursTest {
  @Test
  fun `keeps the packets the container flags as keys, in any decode order`() {
    parseKeyPackets(BFRAME_LISTING) shouldBe listOf(1.seconds, 2.seconds)
  }

  @Test
  fun `skips a blank line and a packet with no time`() {
    parseKeyPackets("\nN/A,K__\n0.5,K__\n") shouldBe listOf(500.milliseconds)
  }

  @Test
  fun `names the key at or before the time and the first one after it`() {
    val ask = KeyAsk(1_500.milliseconds, 1_250.milliseconds, 1_750.milliseconds)
    val keys = listOf(1.seconds, 2.seconds)

    neighboursAmong(keys, ask).before shouldBe null
    neighboursAmong(keys, ask).after shouldBe null

    val wide = KeyAsk(1_500.milliseconds, 1_000.milliseconds, 2_000.milliseconds)
    neighboursAmong(keys, wide).before shouldBe 1.seconds
    neighboursAmong(keys, wide).after shouldBe 2.seconds
  }

  @Test
  fun `a key on the time counts as before and not after`() {
    val ask = KeyAsk(1.seconds, 500.milliseconds, 1_500.milliseconds)

    val neighbours = neighboursAmong(listOf(1.seconds, 1_200.milliseconds), ask)

    neighbours.before shouldBe 1.seconds
    neighbours.after shouldBe 1_200.milliseconds
  }

  @Test
  fun `honours the reach on both sides`() {
    val ask = KeyAsk(5.seconds, 4_800.milliseconds, 5_200.milliseconds)

    val neighbours = neighboursAmong(listOf(4.seconds, 6.seconds), ask)

    neighbours.before shouldBe null
    neighbours.after shouldBe null
  }

  @Test
  fun `reads demux only over the reach`() {
    val command = syncNeighboursArguments(toolchain(), PATH, 1_250.milliseconds, 1_750.milliseconds)

    command.after("-read_intervals") shouldBe "${printed(1_250.milliseconds)}%${printed(1_750.milliseconds)}"
    command.after("-show_entries") shouldBe "packet=pts_time,flags"
    command.contains("-skip_frame") shouldBe false
    command.last() shouldBe PATH
  }

  @Test
  fun `a window covers an ask inside it and no other`() {
    val windows = KeyWindows()
    windows.add(1.seconds..2.seconds, listOf(1.seconds, 2.seconds))

    windows.covers(KeyAsk(1_500.milliseconds, 1_200.milliseconds, 1_800.milliseconds)) shouldBe true
    windows.covers(KeyAsk(1_500.milliseconds, 1_200.milliseconds, 2_200.milliseconds)) shouldBe false
    windows.covers(KeyAsk(1_500.milliseconds, 900.milliseconds, 1_800.milliseconds)) shouldBe false
  }

  @Test
  fun `windows that touch or overlap merge, so an ask across them is covered`() {
    val windows = KeyWindows()
    windows.add(1.seconds..3.seconds, listOf(1.seconds, 3.seconds))
    windows.add(5.seconds..7.seconds, listOf(5.seconds, 7.seconds))
    windows.add(3.seconds..5.seconds, listOf(4.seconds))

    windows.windowCount shouldBe 1
    windows.covers(KeyAsk(4.seconds, 2.seconds, 6.seconds)) shouldBe true
    windows.neighbours(KeyAsk(4_500.milliseconds, 2.seconds, 6.seconds)).before shouldBe 4.seconds
    windows.neighbours(KeyAsk(4_500.milliseconds, 2.seconds, 6.seconds)).after shouldBe 5.seconds
  }

  @Test
  fun `windows with a gap stay apart and an ask over the gap is not covered`() {
    val windows = KeyWindows()
    windows.add(1.seconds..2.seconds, emptyList())
    windows.add(4.seconds..5.seconds, emptyList())

    windows.windowCount shouldBe 2
    windows.covers(KeyAsk(3.seconds, 1.seconds, 5.seconds)) shouldBe false
  }

  private fun printed(value: Duration): String = formatSeconds(value.toDouble(DurationUnit.SECONDS))

  private fun List<String>.after(flag: String): String = this[indexOf(flag) + 1]

  private fun toolchain() =
    Toolchain(
      ffmpeg = "/usr/bin/ffmpeg",
      ffprobe = "/usr/bin/ffprobe",
      version = FfmpegVersion("ffmpeg version 9.0.1", 9, 0),
      filters = emptySet(),
      encoders = emptySet(),
    )

  private companion object {
    const val PATH = "/clips/long.mp4"
  }
}
