package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.test.MovieBoxes.ascii
import dev.jordond.filmstrip.test.MovieBoxes.box
import dev.jordond.filmstrip.test.MovieBoxes.fullBox
import dev.jordond.filmstrip.test.MovieBoxes.handler
import dev.jordond.filmstrip.test.MovieBoxes.mediaHeader
import dev.jordond.filmstrip.test.MovieBoxes.movieHeader
import dev.jordond.filmstrip.test.MovieBoxes.u32
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test

class Media3Mp4PatchTest {
  private val ftyp = box("ftyp", ascii("isom") + u32(512) + ascii("isom") + ascii("iso2") + ascii("mp41"))

  private val moov = box("moov", movieHeader(1000, 2000))

  @Test
  fun `a mov gets the quicktime brand in every brand field and no box moves`() =
    runTest {
      val written = ftyp + moov
      val file = fileOf(written)

      Media3Mp4Patch.patch(file.path, Container.Mov) shouldBe null

      val patched = file.readBytes()
      patched.size shouldBe written.size
      patched.copyOfRange(0, 8) shouldBe written.copyOfRange(0, 8)
      patched.copyOfRange(8, 12) shouldBe ascii("qt  ")
      patched.copyOfRange(12, 16) shouldBe byteArrayOf(0, 0, 2, 0)
      listOf(16, 20, 24).forEach { patched.copyOfRange(it, it + 4) shouldBe ascii("qt  ") }
      patched.copyOfRange(ftyp.size, patched.size) shouldBe moov
    }

  @Test
  fun `an mp4 is left as the muxer wrote it`() =
    runTest {
      val written = ftyp + moov
      val file = fileOf(written)

      Media3Mp4Patch.patch(file.path, Container.Mp4) shouldBe null

      file.readBytes() shouldBe written
    }

  @Test
  fun `a mov with no file type box is refused naming the muxer`() =
    runTest {
      val file = fileOf(moov)

      Media3Mp4Patch.patch(file.path, Container.Mov).shouldNotBeNullAnd { it shouldContain Media3Mp4Patch.MUXER }
    }

  @Test
  fun `the pasp and tkhd of a copy take the ratio media3 read`() =
    runTest {
      val file = fileOf(ftyp + videoMoov(width = 480, height = 360))

      Media3Mp4Patch.patch(file.path, Container.Mp4, videoFormat(480, 360, 4f / 3f)) shouldBe null

      val patched = file.readBytes()
      u32At(patched, indexOf(patched, "pasp") + 4) shouldBe 4
      u32At(patched, indexOf(patched, "pasp") + 8) shouldBe 3
      val width = indexOf(patched, "tkhd") + TKHD_WIDTH_AT
      u32At(patched, width) shouldBe (640L shl 16)
      u32At(patched, width + 4) shouldBe (360L shl 16)
    }

  @Test
  fun `a ratio outside the plausible band writes square pixels and the stored size`() =
    runTest {
      val file = fileOf(ftyp + videoMoov(width = 480, height = 360))

      Media3Mp4Patch.patch(file.path, Container.Mp4, videoFormat(480, 360, 100f)) shouldBe null

      val patched = file.readBytes()
      u32At(patched, indexOf(patched, "pasp") + 4) shouldBe 1
      u32At(patched, indexOf(patched, "pasp") + 8) shouldBe 1
      u32At(patched, indexOf(patched, "tkhd") + TKHD_WIDTH_AT) shouldBe (480L shl 16)
    }

  @Test
  fun `a copy of a movie with no pasp box is refused naming the muxer`() =
    runTest {
      val file = fileOf(ftyp + moov)

      Media3Mp4Patch
        .patch(file.path, Container.Mp4, videoFormat(480, 360, 4f / 3f))
        .shouldNotBeNullAnd { it shouldContain Media3Mp4Patch.MUXER }
    }

  @Test
  fun `a mov copy with no pasp box is refused before its brand is written`() =
    runTest {
      val written = ftyp + moov
      val file = fileOf(written)

      Media3Mp4Patch
        .patch(file.path, Container.Mov, videoFormat(480, 360, 4f / 3f))
        .shouldNotBeNullAnd { it shouldContain Media3Mp4Patch.MUXER }

      file.readBytes() shouldBe written
    }

  @Test
  fun `the fraction reads back as the same float`() {
    pixelAspectFractionOf(4f / 3f) shouldBe (4L to 3L)
    pixelAspectFractionOf(10f / 11f) shouldBe (10L to 11L)
    pixelAspectFractionOf(40f / 33f) shouldBe (40L to 33L)
    pixelAspectFractionOf(64f / 45f) shouldBe (64L to 45L)
    pixelAspectFractionOf(1f) shouldBe (1L to 1L)
    listOf(80L to 66L, 65534L to 65535L).forEach { (horizontal, vertical) ->
      val ratio = horizontal.toFloat() / vertical
      pixelAspectFractionOf(ratio).let { it.first.toFloat() / it.second } shouldBe ratio
    }
  }

  private fun videoFormat(
    width: Int,
    height: Int,
    ratio: Float,
  ): Format =
    Format
      .Builder()
      .setSampleMimeType(MimeTypes.VIDEO_H264)
      .setWidth(width)
      .setHeight(height)
      .setPixelWidthHeightRatio(ratio)
      .build()

  private fun videoMoov(
    width: Long,
    height: Long,
  ): ByteArray {
    val header =
      fullBox(
        "tkhd",
        0,
        u32(0) + u32(0) + u32(1) + u32(0) + u32(1000) + ByteArray(8 + 8 + 36) + u32(width shl 16) + u32(height shl 16),
        flags = 3,
      )
    val entry = box("avc1", ByteArray(78) + box("pasp", u32(1) + u32(1)))
    val table = box("stbl", box("stsd", u32(0) + u32(1) + entry))
    val track = box("trak", header + box("mdia", mediaHeader(1000, 1000) + handler("vide") + box("minf", table)))
    return box("moov", movieHeader(1000, 2000) + track)
  }

  private fun indexOf(
    bytes: ByteArray,
    type: String,
  ): Int = bytes.indices.first { index -> ascii(type).indices.all { bytes[index + it] == ascii(type)[it] } }

  private fun u32At(
    bytes: ByteArray,
    at: Int,
  ): Long = (0 until 4).fold(0L) { all, it -> (all shl 8) or (bytes[at + it].toLong() and 0xFF) }

  private fun fileOf(bytes: ByteArray): File =
    File.createTempFile("patch", ".mov").also {
      it.deleteOnExit()
      it.writeBytes(bytes)
    }

  private companion object {
    const val TKHD_WIDTH_AT = 80
  }

  private inline fun String?.shouldNotBeNullAnd(check: (String) -> Unit) = check(checkNotNull(this))
}
