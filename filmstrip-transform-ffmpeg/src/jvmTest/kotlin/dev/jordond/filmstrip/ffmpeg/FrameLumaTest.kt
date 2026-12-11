package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.motion.FrameLuma
import dev.jordond.filmstrip.ffmpeg.internal.motion.rawFormatNamed
import dev.jordond.filmstrip.ffmpeg.support.MovingFootage
import dev.jordond.filmstrip.ffmpeg.support.Picture
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.motionSizeOf
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class FrameLumaTest {
  @Test
  fun `each cell is the average of the luma it covers`() {
    listOf(Size(320, 180), Size(1280, 720), Size(202, 360), Size(96, 54)).forEach { size ->
      val picture =
        Picture(
          size,
          DoubleArray(size.width * size.height) { MovingFootage.textureAt(it % size.width, it / size.width) },
        ).rounded()
      val format = rawFormatNamed("yuv420p").shouldNotBeNull()
      val luma = FrameLuma(format, size, "bt709", isFullRange = false).of(picture.planes())
      val expected = picture.motionLuma()

      Size(luma.width, luma.height) shouldBe motionSizeOf(size)
      luma.codes.forEachIndexed { cell, code ->
        withClue("$size cell $cell") { code shouldBe (expected.codes[cell] plusOrMinus 0.05f) }
      }
    }
  }

  @Test
  fun `a colour has one luma however it is stored`() {
    val red = 0.2126f * 255
    flat("yuv420p", listOf(63, 102, 240), "bt709") shouldBe (red plusOrMinus 0.7f)
    flat("yuv420p", listOf(81, 90, 240), "smpte170m") shouldBe (red plusOrMinus 0.7f)
    flat("yuv444p10le", listOf(294, 387, 960), "bt2020nc") shouldBe (red plusOrMinus 0.7f)
    flat("yuvj420p", listOf(76, 85, 255), "bt470bg", isFullRange = true) shouldBe (red plusOrMinus 0.9f)
    flat("gbrp", listOf(0, 0, 255), null) shouldBe (red plusOrMinus 0.1f)
    flat("gbrp16le", listOf(0, 0, 65535), null) shouldBe (red plusOrMinus 0.1f)
    flat("yuva420p", listOf(63, 102, 240, 128), "bt709") shouldBe (red * 128 / 255 plusOrMinus 0.7f)
    flat("gbrap", listOf(0, 0, 255, 128), null) shouldBe (red * 128 / 255 plusOrMinus 0.1f)
    flat("yuv420p", listOf(16, 128, 128), null) shouldBe (0f plusOrMinus 0.01f)
    flat("yuv420p", listOf(235, 128, 128), null) shouldBe (255f plusOrMinus 0.01f)
  }

  private fun flat(
    name: String,
    codes: List<Int>,
    matrix: String?,
    isFullRange: Boolean = false,
  ): Float {
    val format = rawFormatNamed(name).shouldNotBeNull()
    val size = Size(64, 36)
    val frame = ByteArray(format.bytesOf(size))
    format.planesOf(size).forEachIndexed { index, plane ->
      repeat(plane.width * plane.height) {
        if (format.bytesPerSample == 1) {
          frame[plane.offset + it] = codes[index].toByte()
        } else {
          frame[plane.offset + it * 2] = codes[index].toByte()
          frame[plane.offset + it * 2 + 1] = (codes[index] shr 8).toByte()
        }
      }
    }
    return FrameLuma(format, size, matrix, isFullRange).of(frame).codes.let { it[it.size / 2] }
  }
}
