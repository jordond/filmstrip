package dev.jordond.filmstrip.media3.internal.encoder

import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class Vp9CodecPrivateTest {
  @Test
  fun `an 8 bit bt709 limited format gives profile 0 and its level`() {
    vp9CodecPrivateOf(format(640, 360, 30f)).shouldNotBeNull() shouldBe
      byteArrayOf(1, 0, 0, 0, 0, 21, 0x82.toByte(), 1, 1, 1, 0, 0)
  }

  @Test
  fun `a vpcc config is told apart from a matroska one`() {
    withConfig(byteArrayOf(1, 0, 0, 0, 0)).carriesVpcC() shouldBe true
    withConfig(byteArrayOf(1, 1, 0, 2, 1, 0)).carriesVpcC() shouldBe false
    format(640, 360, 30f).carriesVpcC() shouldBe false
  }

  @Test
  fun `a matroska config names the profile the chroma and the bit depth`() {
    val profileOne = withConfig(byteArrayOf(1, 1, 1, 2, 1, 0, 3, 1, 8, 4, 1, 3))
    val profileTwo = withConfig(byteArrayOf(1, 1, 2, 2, 1, 0, 3, 1, 10, 4, 1, 1))

    val one = vp9CodecPrivateOf(profileOne).shouldNotBeNull()
    val two = vp9CodecPrivateOf(profileTwo).shouldNotBeNull()

    one[4] shouldBe 1
    (one[6].toInt() and 0xFF) shouldBe ((8 shl 4) or (3 shl 1) or 0)
    two[4] shouldBe 2
    (two[6].toInt() and 0xFF) shouldBe ((10 shl 4) or (1 shl 1) or 0)
  }

  @Test
  fun `a matroska config naming only a chroma other than 4 2 0 gets the profile that holds it`() {
    val eight = vp9CodecPrivateOf(withConfig(byteArrayOf(4, 1, 3))).shouldNotBeNull()
    val ten = vp9CodecPrivateOf(withConfig(byteArrayOf(3, 1, 10, 4, 1, 3))).shouldNotBeNull()

    eight[4] shouldBe 1
    ten[4] shouldBe 3
  }

  @Test
  fun `a matroska config the copy cannot read is not guessed`() {
    vp9CodecPrivateOf(withConfig(byteArrayOf(1, 1, 1))).shouldBeNull()
    vp9CodecPrivateOf(withConfig(byteArrayOf(1, 1, 1, 2, 3, 0))).shouldBeNull()
    vp9CodecPrivateOf(withConfig(byteArrayOf(1, 1, 7, 4, 1, 1))).shouldBeNull()
    vp9CodecPrivateOf(withConfig(byteArrayOf(1, 0, 0, 0, 1))).shouldBeNull()
  }

  @Test
  fun `a vpcc config is rewritten into the matroska form`() {
    val vpcC = byteArrayOf(1, 0, 0, 0, 1, 21, ((8 shl 4) or (3 shl 1)).toByte(), 1, 1, 1, 0, 0)

    vp9MatroskaPrivateOf(withConfig(vpcC)).shouldNotBeNull() shouldBe byteArrayOf(1, 1, 1, 2, 1, 21, 3, 1, 8, 4, 1, 3)
  }

  @Test
  fun `the level is the lowest that holds the picture and the sample rate`() {
    levelOf(640, 360, 30f) shouldBe 21
    levelOf(1920, 1080, 30f) shouldBe 40
    levelOf(1920, 1080, 60f) shouldBe 41
    levelOf(192, 108, 30f) shouldBe 10
    levelOf(256, 144, 30f) shouldBe 11
  }

  @Test
  fun `the middle rows of the level table follow the vp9 levels definition`() {
    levelOf(960, 576, 30f) shouldBe 30
    levelOf(960, 576, 40f) shouldBe 31
    levelOf(1280, 720, 30f) shouldBe 31
    levelOf(3840, 2160, 30f) shouldBe 50
    levelOf(3840, 2160, 60f) shouldBe 51
    levelOf(3840, 2160, 70f) shouldBe 51
    levelOf(3840, 2160, 71f) shouldBe 52
    levelOf(3840, 2160, 120f) shouldBe 52
    levelOf(1280, 720, 40f) shouldBe 31
    levelOf(1280, 720, 41f) shouldBe 40
    levelOf(7680, 4320, 30f) shouldBe 60
    levelOf(7680, 4320, 60f) shouldBe 61
    levelOf(7680, 4320, 120f) shouldBe 62
  }

  @Test
  fun `a 10 bit format gives profile 2 and its bit depth`() {
    val payload = vp9CodecPrivateOf(format(1280, 720, 30f, ColorInfo.SDR_BT709_LIMITED.tenBit())).shouldNotBeNull()

    payload[4] shouldBe 2
    payload[6] shouldBe 0xA2.toByte()
  }

  @Test
  fun `a full range format sets the range flag`() {
    val full = format(640, 360, 30f, ColorInfo.SRGB_BT709_FULL)

    vp9CodecPrivateOf(full).shouldNotBeNull()[6] shouldBe 0x83.toByte()
  }

  @Test
  fun `a format with no rate takes the rate the probe read`() {
    val bare = format(1920, 1080, Format.NO_VALUE.toFloat())

    vp9CodecPrivateOf(bare, probedRate = 60f).shouldNotBeNull()[5] shouldBe 41
    vp9CodecPrivateOf(bare, probedRate = 30f).shouldNotBeNull()[5] shouldBe 40
  }

  @Test
  fun `a format and a probe with no rate leave the picture to decide the level`() {
    vp9CodecPrivateOf(format(1920, 1080, Format.NO_VALUE.toFloat())).shouldNotBeNull()[5] shouldBe 40
  }

  @Test
  fun `a rate on the format wins over the probe`() {
    vp9CodecPrivateOf(format(1920, 1080, 30f), probedRate = 60f).shouldNotBeNull()[5] shouldBe 40
  }

  private fun levelOf(
    width: Int,
    height: Int,
    rate: Float,
  ): Int = vp9CodecPrivateOf(format(width, height, rate)).shouldNotBeNull()[5].toInt()

  private fun withConfig(config: ByteArray): Format =
    format(640, 360, 30f).buildUpon().setInitializationData(listOf(config)).build()

  private fun ColorInfo.tenBit(): ColorInfo = buildUpon().setLumaBitdepth(10).setChromaBitdepth(10).build()

  private fun format(
    width: Int,
    height: Int,
    rate: Float,
    color: ColorInfo = ColorInfo.SDR_BT709_LIMITED,
  ): Format =
    Format
      .Builder()
      .setSampleMimeType(MimeTypes.VIDEO_VP9)
      .setWidth(width)
      .setHeight(height)
      .setFrameRate(rate)
      .setColorInfo(color)
      .build()
}
