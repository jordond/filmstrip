package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test

class StereoFoldTest {
  @Test
  fun `each surround channel lands on the side it sits on`() {
    val cases =
      listOf(
        0 to listOf(LEVEL, 0),
        1 to listOf(0, LEVEL),
        2 to listOf(HALF_POWER_LEVEL, HALF_POWER_LEVEL),
        3 to listOf(HALF_LEVEL, HALF_LEVEL),
        4 to listOf(HALF_POWER_LEVEL, 0),
        5 to listOf(0, HALF_POWER_LEVEL),
      )

    cases.forEach { (channel, stereo) ->
      folded(channels = 6, sounding = channel) shouldBe stereo
    }
  }

  @Test
  fun `a 7 1 source folds its side pair like its back pair`() {
    folded(channels = 8, sounding = 6) shouldBe listOf(HALF_POWER_LEVEL, 0)
    folded(channels = 8, sounding = 7) shouldBe listOf(0, HALF_POWER_LEVEL)
  }

  @Test
  fun `every count from three to six and eight comes out stereo`() {
    listOf(3, 4, 5, 6, 8).forEach { channels ->
      stereoFold().configure(formatOf(channels)).channelCount shouldBe 2
    }
  }

  @Test
  fun `mono and stereo pass through untouched`() {
    listOf(1, 2).forEach { channels ->
      val fold = stereoFold()
      fold.configure(formatOf(channels))
      fold.isActive shouldBe false
    }
  }

  @Test
  fun `a count with no layout is refused`() {
    shouldThrow<AudioProcessor.UnhandledAudioFormatException> { stereoFold().configure(formatOf(7)) }
  }

  private fun folded(
    channels: Int,
    sounding: Int,
  ): List<Int> {
    val fold = stereoFold()
    fold.configure(formatOf(channels))
    fold.flush(AudioProcessor.StreamMetadata.DEFAULT)
    val frame = ByteBuffer.allocateDirect(channels * Short.SIZE_BYTES).order(ByteOrder.nativeOrder())
    repeat(channels) { frame.putShort(if (it == sounding) LEVEL.toShort() else 0) }
    frame.flip()
    fold.queueInput(frame)
    val output = fold.output
    return List(output.remaining() / Short.SIZE_BYTES) { output.short.toInt() }
  }

  private fun formatOf(channels: Int) = AudioProcessor.AudioFormat(SAMPLE_RATE, channels, C.ENCODING_PCM_16BIT)

  private companion object {
    const val SAMPLE_RATE = 44_100
    const val LEVEL = 10_000
    val HALF_LEVEL = (LEVEL * 0.5f).toInt()
    val HALF_POWER_LEVEL = (LEVEL * 0.7071f).toInt()
  }
}
