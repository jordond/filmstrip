package dev.jordond.filmstrip.picture

import dev.jordond.filmstrip.picture.fixtures.JxlBits
import dev.jordond.filmstrip.picture.fixtures.jxlBoxed
import dev.jordond.filmstrip.picture.heif.SpsShape
import dev.jordond.filmstrip.picture.heif.TestHeic
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class PictureAlphaTest {
  @Test
  fun `a png of colour type 6 or 4 carries alpha and the other colour types do not`() {
    pictureHasAlphaOf(png(colourType = 6)) shouldBe true
    pictureHasAlphaOf(png(colourType = 4)) shouldBe true
    pictureHasAlphaOf(png(colourType = 2)) shouldBe false
    pictureHasAlphaOf(png(colourType = 0)) shouldBe false
    pictureHasAlphaOf(png(colourType = 3)) shouldBe false
  }

  @Test
  fun `a png with a tRNS chunk ahead of its pixels carries alpha`() {
    val palette = chunk("PLTE", ByteArray(6)) + chunk("tRNS", ByteArray(2))

    pictureHasAlphaOf(png(colourType = 3, before = palette)) shouldBe true
    pictureHasAlphaOf(png(colourType = 2, before = chunk("tRNS", ByteArray(6)))) shouldBe true
  }

  @Test
  fun `a tRNS chunk after the first IDAT is not looked for`() {
    pictureHasAlphaOf(png(colourType = 2) + chunk("tRNS", ByteArray(6))) shouldBe false
  }

  @Test
  fun `a webp reads its alpha from the VP8X flag or the VP8L bit`() {
    pictureHasAlphaOf(webp("VP8X", ByteArray(10).also { it[0] = 0x10 })) shouldBe true
    pictureHasAlphaOf(webp("VP8X", ByteArray(10))) shouldBe false
    pictureHasAlphaOf(webp("VP8L", byteArrayOf(0x2F, 0, 0, 0, 0x10))) shouldBe true
    pictureHasAlphaOf(webp("VP8L", byteArrayOf(0x2F, 0, 0, 0, 0))) shouldBe false
    pictureHasAlphaOf(webp("VP8 ", ByteArray(10))) shouldBe false
  }

  @Test
  fun `a header that is not a png or a webp or stops short reads as opaque`() {
    pictureHasAlphaOf(ByteArray(0)) shouldBe false
    pictureHasAlphaOf(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())) shouldBe false
    pictureHasAlphaOf(png(colourType = 6).copyOf(20)) shouldBe false
  }

  @Test
  fun `a heic with an alpha item carries alpha and the same bytes without the reference do not`() {
    val sps = listOf(SpsShape().nal())

    pictureHasAlphaOf(TestHeic(sps, alphas = 1).bytes()) shouldBe true
    pictureHasAlphaOf(TestHeic(sps, alphas = 1, emptyAlphaEntries = true).bytes()) shouldBe false
    pictureHasAlphaOf(TestHeic(sps).bytes()) shouldBe false
  }

  @Test
  fun `a heif whose meta box ends past 64 KiB reads its alpha through the ranged overload`() =
    runTest {
      val bytes = TestHeic(listOf(SpsShape().nal()), alphas = 1, mdatFirst = true, coded = ByteArray(100_000)).bytes()
      val reads = mutableListOf<Int>()

      val alpha =
        pictureHasAlphaOf(bytes.size.toLong()) { start, count ->
          reads += count
          bytes.copyOfRange(start.toInt(), start.toInt() + count)
        }

      alpha shouldBe true
      (reads.sum() < bytes.size) shouldBe true
    }

  @Test
  fun `a gif is transparent on a flagged index in the last control before its first image`() {
    pictureHasAlphaOf(gif(control = 0x01)) shouldBe true
    pictureHasAlphaOf(gif(control = 0x00)) shouldBe false
    pictureHasAlphaOf(gif(control = null)) shouldBe false
    pictureHasAlphaOf(gif(control = 0x01, secondControl = 0x00)) shouldBe false
    pictureHasAlphaOf(gif(control = 0x00, secondControl = 0x01)) shouldBe true
  }

  @Test
  fun `a gif whose first image does not cover the screen is transparent where it does not`() {
    pictureHasAlphaOf(gif(control = 0x00, screen = 8, image = 4)) shouldBe true
    pictureHasAlphaOf(gif(control = 0x00, screen = 8, image = 8)) shouldBe false
    pictureHasAlphaOf(gif(control = 0x00, screen = 8, image = 8, left = 1)) shouldBe true
    pictureHasAlphaOf(gif(control = 0x00, screen = 8, image = 8, top = 1)) shouldBe true
  }

  @Test
  fun `a gif with the flag on its second frame only is opaque`() {
    val second = byteArrayOf(0x21, 0xF9.toByte(), 4, 0x01, 0, 0, 0, 0) + gifImage(8, 0, 0)

    pictureHasAlphaOf(gif(control = 0x00) + second) shouldBe false
  }

  @Test
  fun `a jxl codestream reads an alpha extra channel from cjxl -d 0 of a 4x4 rgba png`() {
    pictureHasAlphaOf(hex(CJXL_RGBA)) shouldBe true
    pictureHasAlphaOf(jxlBoxed(hex(CJXL_RGBA))) shouldBe true
    pictureHasAlphaOf(hex(CJXL_BOXED_RGBA)) shouldBe true
  }

  @Test
  fun `a jxl codestream of a 4x4 rgb png has no extra channel`() {
    pictureHasAlphaOf(hex(CJXL_RGB)) shouldBe false
    pictureHasAlphaOf(jxlBoxed(hex(CJXL_RGB))) shouldBe false
  }

  @Test
  fun `a jxl alpha channel behind a depth channel is found and one with a long name too`() {
    pictureHasAlphaOf(jxl(DEPTH, ALPHA)) shouldBe true
    pictureHasAlphaOf(jxl(ALPHA.copy(name = 60))) shouldBe true
    pictureHasAlphaOf(jxl(DEPTH.copy(name = 60), ALPHA.copy(name = 60))) shouldBe true
    pictureHasAlphaOf(jxl(DEPTH, DEPTH)) shouldBe false
    pictureHasAlphaOf(jxl()) shouldBe false
  }

  @Test
  fun `a jxl alpha channel is found at the last of 256 channels with the longest names and not past it`() {
    val longest = DEPTH.copy(name = 1071)

    pictureHasAlphaOf(jxl(*Array(255) { longest }, ALPHA)) shouldBe true
    pictureHasAlphaOf(jxl(*Array(256) { longest }, ALPHA)) shouldBe false
  }

  @Test
  fun `a jxl whose metadata stops inside a channel reads as opaque`() {
    val whole = jxl(DEPTH.copy(name = 60), DEPTH, ALPHA)

    pictureHasAlphaOf(whole.copyOf(40)) shouldBe false
    pictureHasAlphaOf(whole.copyOf(14)) shouldBe false
    pictureHasAlphaOf(whole.copyOf(4)) shouldBe false
  }

  private data class Channel(
    val type: Int,
    val name: Int = 0,
  )

  private fun jxl(vararg channels: Channel): ByteArray {
    val bits =
      JxlBits()
        .write(1, 1)
        .write(3, 5)
        .write(1, 3)
        .write(0, 1)
        .write(0, 1)
        .write(0, 1)
        .write(0, 2)
        .write(1, 1)
    when {
      channels.size < 2 -> bits.write(channels.size, 2)
      channels.size < 18 -> bits.write(2, 2).write(channels.size - 2, 4)
      else -> bits.write(3, 2).write(channels.size - 1, 12)
    }
    for (channel in channels) {
      bits.write(0, 1)
      if (channel.type == 0) bits.write(0, 2) else bits.write(1, 2)
      bits.write(0, 1).write(0, 2).write(0, 2)
      if (channel.name == 0) bits.write(0, 2) else bits.write(3, 2).write(channel.name - 48, 10)
      repeat(channel.name) { bits.write('a'.code, 8) }
      if (channel.type == 0) bits.write(0, 1)
    }

    return byteArrayOf(0xFF.toByte(), 0x0A) + bits.toByteArray() + ByteArray(8)
  }

  private fun gif(
    control: Int?,
    secondControl: Int? = null,
    screen: Int = 8,
    image: Int = 8,
    left: Int = 0,
    top: Int = 0,
  ): ByteArray {
    var bytes = "GIF89a".encodeToByteArray() + byteArrayOf(screen.toByte(), 0, screen.toByte(), 0, 0, 0, 0)
    for (flags in listOfNotNull(control, secondControl)) {
      bytes += byteArrayOf(0x21, 0xF9.toByte(), 4, flags.toByte(), 0, 0, 0, 0)
    }

    return bytes + gifImage(image, left, top)
  }

  private fun gifImage(
    side: Int,
    left: Int,
    top: Int,
  ): ByteArray =
    byteArrayOf(0x2C, left.toByte(), 0, top.toByte(), 0, side.toByte(), 0, side.toByte(), 0, 0, 2, 1, 0, 0, 0x3B)

  private fun hex(text: String): ByteArray =
    ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

  private fun png(
    colourType: Int,
    before: ByteArray = ByteArray(0),
  ): ByteArray {
    val header = ByteArray(13)
    header[3] = 1
    header[7] = 1
    header[8] = 8
    header[9] = colourType.toByte()

    return SIGNATURE + chunk("IHDR", header) + before + chunk("IDAT", ByteArray(4))
  }

  private fun chunk(
    type: String,
    data: ByteArray,
  ): ByteArray = byteArrayOf(0, 0, 0, data.size.toByte()) + type.encodeToByteArray() + data + ByteArray(4)

  private fun webp(
    chunkType: String,
    data: ByteArray,
  ): ByteArray =
    "RIFF".encodeToByteArray() + ByteArray(4) + "WEBP".encodeToByteArray() + chunkType.encodeToByteArray() +
      ByteArray(4) + data

  private companion object {
    val DEPTH = Channel(1)
    val ALPHA = Channel(0)
    const val CJXL_RGBA = "ff0a1810b0120800100054004b188b15c249c2e501c420000000c0400080010000"
    const val CJXL_RGB = "ff0a181010090800010048004b188b15c249c2e501c420000000c0400000"
    const val CJXL_BOXED_RGBA =
      "0000000c4a584c200d0a870a00000014667479706a786c20000000006a786c20000000296a786c63ff0a1810b0120800" +
        "100054004b188b15c249c2e501c420000000c0400080010000"
    val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
  }
}
