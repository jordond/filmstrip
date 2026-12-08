package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.HeicEncodedPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class WebDeclaredExtentTest {
  @Test
  fun everyFormatWithAnOversizedHeaderIsRefusedBeforeTheBrowserDecodesIt() =
    runTest {
      val headers =
        mapOf(
          "jpeg" to jpeg(SIDE),
          "webp" to webp(SIDE),
          "jxl" to jxl(SIDE),
          "heic" to heic(),
        )
      for ((name, bytes) in headers) {
        val source = ImageSource.ofBytes(bytes)
        val images = OverlayImages()
        images.preload(source)

        val decode = images[source].shouldBeInstanceOf<OverlayDecode.Refused>()
        if (name != "heic") {
          withClue("$name refused with ${decode.message}") { decode.message.contains("$SIDE by $SIDE") shouldBe true }
        }
      }
    }

  @Test
  fun aHeaderInsideTheBudgetIsNotRefusedOnItsSize() {
    declaredExtentRefusal(Size(4000, 3000)) shouldBe null
    declaredExtentRefusal(Size(SIDE, SIDE)).shouldBeInstanceOf<String>()
  }

  private fun jpeg(side: Int): ByteArray {
    val tall = byteArrayOf((side shr 8).toByte(), side.toByte())
    val frame = byteArrayOf(0x08) + tall + tall + byteArrayOf(0x01, 0x01, 0x11, 0x00)
    val length = frame.size + 2
    return byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xC0.toByte(), 0, length.toByte()) +
      frame + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
  }

  private fun webp(side: Int): ByteArray {
    val value = side - 1
    val sides = byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte())
    val chunk = "VP8X".encodeToByteArray() + byteArrayOf(10, 0, 0, 0) + ByteArray(4) + sides + sides
    val body = "WEBP".encodeToByteArray() + chunk
    val size = body.size
    return "RIFF".encodeToByteArray() +
      byteArrayOf(size.toByte(), (size shr 8).toByte(), 0, 0) + body
  }

  private fun jxl(side: Int): ByteArray {
    val bits = ArrayList<Int>()

    fun write(
      value: Long,
      count: Int,
    ) {
      for (index in 0 until count) bits += ((value shr index) and 1L).toInt()
    }
    write(0, 1)
    write(3, 2)
    write((side - 1).toLong(), 30)
    write(0, 3)
    write(3, 2)
    write((side - 1).toLong(), 30)
    write(1, 1)
    val packed = ByteArray((bits.size + 7) / 8 + 8)
    bits.forEachIndexed { index, bit ->
      packed[index / 8] =
        (packed[index / 8].toInt() or (bit shl (index % 8))).toByte()
    }
    return byteArrayOf(0xFF.toByte(), 0x0A) + packed
  }

  private fun heic(): ByteArray {
    val bytes = HeicEncodedPictures.RED.bytes().copyOf()
    val tag = "ispe".encodeToByteArray()
    var at = 0
    while (at < bytes.size - tag.size) {
      if (tag.indices.all { bytes[at + it] == tag[it] }) {
        for (offset in intArrayOf(8, 12)) {
          val field = at + offset
          bytes[field] = (SIDE shr 24).toByte()
          bytes[field + 1] = (SIDE shr 16).toByte()
          bytes[field + 2] = (SIDE shr 8).toByte()
          bytes[field + 3] = SIDE.toByte()
        }
        at += tag.size
      } else {
        at++
      }
    }
    return bytes
  }

  private companion object {
    const val SIDE = 20000
  }
}
