package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.mockk
import kotlin.math.roundToLong
import kotlin.test.Test

/**
 * The effect that moves the frames media3 generates for a picture onto the slots of the output grid.
 */
class PictureSlotsTest {
  private val outputs = mutableListOf<Long>()
  private val processed = mutableListOf<GlTextureInfo>()

  @Test
  fun `each frame generated at the whole rate above an NTSC rate is written on its own slot`() {
    val rate = FrameRate.ntsc(30)
    val program = programOf(PictureSlots(startUs = 0L, firstSlot = 0L, slots = 30, rate = rate))

    generatedUs(startUs = 0L, count = 30).forEach { program.handOn(it) }

    outputs shouldBe (0L until 30L).map { outputSlotTime(it, rate).inWholeMicroseconds }
  }

  @Test
  fun `the middle of an item opening on a later slot sits that far past the slot it opens on`() {
    val rate = FrameRate.ntsc(24)
    val firstSlot = 47L
    val startUs = 3_000_000L
    val program = programOf(PictureSlots(startUs, firstSlot, slots = 24, rate = rate))

    program.handOn(generatedUs(startUs, count = 24, wholeRate = 24)[12])

    outputs shouldBe
      listOf(startUs + (outputSlotTime(firstSlot + 12, rate) - outputSlotTime(firstSlot, rate)).inWholeMicroseconds)
  }

  @Test
  fun `a frame past the item's last slot is given straight back and never written`() {
    val program = programOf(PictureSlots(startUs = 0L, firstSlot = 0L, slots = 2, rate = FrameRate.ntsc(30)))

    generatedUs(startUs = 0L, count = 3).forEach { program.handOn(it) }

    outputs.size shouldBe 2
    processed.size shouldBe 3
  }

  @Test
  fun `two effects are equal when they place the same slots`() {
    val rate = FrameRate.ntsc(30)

    PictureSlots(0L, 0L, 30, rate) shouldBe PictureSlots(0L, 0L, 30, rate)
    PictureSlots(0L, 0L, 30, rate) shouldNotBe PictureSlots(0L, 1L, 30, rate)
    PictureSlots(0L, 0L, 30, rate) shouldNotBe PictureSlots(0L, 0L, 30, FrameRate.of(30))
  }

  // Where media3 stamps the frames it generates for a picture held at the whole rate above an NTSC one.
  private fun generatedUs(
    startUs: Long,
    count: Int,
    wholeRate: Int = 30,
  ): List<Long> = List(count) { startUs + (it * 1_000_000.0 / wholeRate).roundToLong() }

  // Queues one frame and releases what it hands on, the way the next effect would.
  private fun PictureSlotsProgram.handOn(atUs: Long) {
    val before = outputs.size
    queueInputFrame(GL, FRAME, atUs)
    if (outputs.size > before) releaseOutputFrame(FRAME)
  }

  private fun programOf(effect: PictureSlots): PictureSlotsProgram =
    PictureSlotsProgram(effect.startUs, effect.firstSlot, effect.slots, effect.rate).also { program ->
      program.setInputListener(
        object : GlShaderProgram.InputListener {
          override fun onInputFrameProcessed(inputTexture: GlTextureInfo) {
            processed += inputTexture
          }
        },
      )
      program.setOutputListener(
        object : GlShaderProgram.OutputListener {
          override fun onOutputFrameAvailable(
            outputTexture: GlTextureInfo,
            presentationTimeUs: Long,
          ) {
            outputs += presentationTimeUs
          }
        },
      )
    }

  private companion object {
    val GL = mockk<GlObjectsProvider>()
    val FRAME = GlTextureInfo(7, -1, -1, 640, 360)
  }
}
