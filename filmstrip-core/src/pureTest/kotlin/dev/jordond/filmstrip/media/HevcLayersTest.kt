package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.heif.SpsShape
import dev.jordond.filmstrip.picture.heif.hvccUnits
import dev.jordond.filmstrip.test.HevcAlphaClips
import dev.jordond.filmstrip.test.WebmAlphaClips
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.io.encoding.Base64
import kotlin.test.Test

class HevcLayersTest {
  private val half = HevcClip(HevcAlphaClips.HALF)
  private val ramp = HevcClip(HevcAlphaClips.RAMP)

  private val vps = byteArrayOf(0x40, 0x01, 0x0C)
  private val sei = hex("4E01A50410007F9080")
  private val basePps = byteArrayOf(0x44, 0x01, 0x40)
  private val alphaPps = byteArrayOf(0x44, 0x09, 0x41)

  private fun sets(
    base: SpsShape = SpsShape(),
    alpha: ByteArray = SpsShape(layer = 1).nal(),
    alphaInfo: List<ByteArray> = listOf(sei),
  ): ByteArray = annexB(listOf(vps, base.nal(), alpha, basePps, alphaPps) + alphaInfo)

  @Test
  fun `the sets of a layered clip split into the picture's and the alpha's`() {
    types(half.csd) shouldBe listOf(32 to 0, 33 to 0, 33 to 1, 34 to 0, 34 to 1, 39 to 0)
    types(hevcBaseLayer(half.csd)) shouldBe listOf(32 to 0, 33 to 0, 34 to 0, 39 to 0)
    types(hevcAlphaSets(half.csd).shouldNotBeNull()) shouldBe listOf(32 to 0, 33 to 0, 34 to 0)
  }

  @Test
  fun `a layered sample splits into the picture's units and the alpha's slices`() {
    val sample = half.samples.single()
    types(sample) shouldBe listOf(39 to 0, 20 to 0, 39 to 1, 20 to 1)
    types(hevcBaseLayer(sample)) shouldBe listOf(39 to 0, 20 to 0)
    types(hevcAlphaLayer(sample).shouldNotBeNull()) shouldBe listOf(20 to 0)
  }

  @Test
  fun `every sample of the ramp gives one slice to each side`() {
    ramp.samples.size shouldBe WebmAlphaClips.RAMP_FRAMES
    hevcAlphaSets(ramp.csd).shouldNotBeNull()
    val kinds = mutableSetOf<Int>()
    for (sample in ramp.samples) {
      val slices = types(sample).filter { it.first < 32 }
      slices.map { it.second } shouldBe listOf(0, 1)
      kinds += slices.map { it.first }
      types(hevcBaseLayer(sample)).filter { it.first < 32 } shouldBe listOf(slices[0])
      types(hevcAlphaLayer(sample).shouldNotBeNull()) shouldBe listOf(slices[1].first to 0)
    }
    kinds shouldContain 21
    kinds shouldContain 8
  }

  @Test
  fun `an alpha slice keeps everything but its layer`() {
    val slice = byteArrayOf(0x2A, 0x0B, 0x11, 0x22)
    hevcAlphaLayer(annexB(listOf(slice))) shouldBe annexB(listOf(byteArrayOf(0x2A, 0x03, 0x11, 0x22)))
  }

  @Test
  fun `a stream with one layer comes back as it is`() {
    val plain = annexB(listOf(vps, SpsShape().nal(), basePps))
    hevcBaseLayer(plain) shouldBeSameInstanceAs plain
    hevcAlphaLayer(plain).shouldBeNull()
    val none = byteArrayOf(1, 2, 3)
    hevcBaseLayer(none) shouldBeSameInstanceAs none
  }

  @Test
  fun `start codes of three and four bytes split alike`() {
    val base = byteArrayOf(0x02, 0x01, 0x55)
    val alpha = byteArrayOf(0x02, 0x09, 0x66)
    val short = byteArrayOf(0, 0, 1) + base + byteArrayOf(0, 0, 1) + alpha
    val mixed = byteArrayOf(0, 0, 0, 1) + base + byteArrayOf(0, 0, 1) + alpha
    for (sample in listOf(short, mixed)) {
      hevcBaseLayer(sample) shouldBe annexB(listOf(base))
      hevcAlphaLayer(sample) shouldBe annexB(listOf(byteArrayOf(0x02, 0x01, 0x66)))
    }
  }

  @Test
  fun `an emulation prevention byte inside a unit is kept`() {
    val base = byteArrayOf(0x02, 0x01, 0, 0, 3, 1, 0x55)
    val alpha = byteArrayOf(0x02, 0x09, 0, 0, 3, 1, 0x66)
    hevcBaseLayer(annexB(listOf(base, alpha))) shouldBe annexB(listOf(base))
    hevcAlphaLayer(annexB(listOf(base, alpha))) shouldBe annexB(listOf(byteArrayOf(0x02, 0x01, 0, 0, 3, 1, 0x66)))
  }

  @Test
  fun `a second layer is alpha only when the stream says so`() {
    hevcAlphaSets(sets()).shouldNotBeNull()
    hevcAlphaSets(sets(alphaInfo = emptyList())).shouldBeNull()
    hevcAlphaSets(sets(alphaInfo = listOf(hex("4E01A50180")))).shouldBeNull()
    hevcAlphaSets(sets(alphaInfo = listOf(sei, hex("4E01A50180")))).shouldBeNull()
    hevcAlphaSets(sets(alphaInfo = listOf(hex("4E0105020102A50410007F9080")))).shouldNotBeNull()
  }

  @Test
  fun `alpha that does not run from 0 to 255 is not read`() {
    val limited = 0x10000000L or (16L shl 16) or (235L shl 7)
    val bytes = ByteArray(4) { (limited shr (24 - 8 * it)).toByte() }
    hevcAlphaSets(sets(alphaInfo = listOf(hex("4E01A504") + bytes + 0x80.toByte()))).shouldBeNull()
  }

  @Test
  fun `alpha in multilayer syntax is not read`() {
    val multilayer = SpsShape(layer = 1).nal()
    multilayer[2] = (multilayer[2].toInt() or 0x0E).toByte()
    hevcAlphaSets(sets(alpha = multilayer)).shouldBeNull()
  }

  @Test
  fun `alpha at ten bits or at another size is not read`() {
    hevcAlphaSets(sets(alpha = SpsShape(layer = 1, bitDepthMinus8 = 2).nal())).shouldBeNull()
    hevcAlphaSets(sets(alpha = SpsShape(layer = 1, width = 128).nal())).shouldBeNull()
    hevcAlphaSets(sets(base = SpsShape(width = 128), alpha = SpsShape(layer = 1, width = 128).nal())).shouldNotBeNull()
  }

  @Test
  fun `a stream missing one of the alpha's sets has no alpha`() {
    hevcAlphaSets(annexB(listOf(vps, SpsShape().nal(), basePps, sei))).shouldBeNull()
    hevcAlphaSets(annexB(listOf(vps, SpsShape().nal(), SpsShape(layer = 1).nal(), basePps, sei))).shouldBeNull()
  }

  @Test
  fun `only a random access slice starts the alpha`() {
    fun starts(type: Int) = hevcAlphaIsKey(annexB(listOf(byteArrayOf((type shl 1).toByte(), 1, 0x55))))
    for (type in listOf(16, 20, 21)) starts(type).shouldBeTrue()
    for (type in listOf(0, 1, 8, 15, 22)) starts(type).shouldBeFalse()
    hevcAlphaIsKey(ByteArray(0)).shouldBeFalse()
  }

  @Test
  fun `a stream cut anywhere does not throw`() {
    val streams = listOf(half.csd, half.samples.single(), sets(), sets(alphaInfo = listOf(hex("4E01FFFFFF"))))
    for (stream in streams) {
      for (end in 0..stream.size) {
        val cut = stream.copyOf(end)
        hevcBaseLayer(cut)
        hevcAlphaLayer(cut)
        hevcAlphaSets(cut)
        hevcAlphaIsKey(cut)
      }
    }
  }

  private class HevcClip(
    encoded: String,
  ) {
    private val bytes = Base64.decode(encoded)

    val csd: ByteArray =
      buildList {
        ByteView(bytes, bytes.size).hvccUnits(after("hvcC")) { _, unit, end -> add(bytes.copyOfRange(unit, end)) }
      }.let(::annexB)

    val samples: List<ByteArray> = samples()

    private fun after(type: String): Int =
      (0..bytes.size - 4).last { at -> type.indices.all { bytes[at + it].toInt() == type[it].code } } + 4

    private fun u32(at: Int): Int =
      (0 until 4).fold(0) { value, it ->
        (value shl 8) or
          (bytes[at + it].toInt() and 0xFF)
      }

    private fun samples(): List<ByteArray> {
      val table = after("stsz") + 4
      val fixed = u32(table)
      val sizes = List(u32(table + 4)) { if (fixed != 0) fixed else u32(table + 8 + 4 * it) }
      var at = u32(after("stco") + 8)
      return sizes.map { size ->
        val end = at + size
        val units = mutableListOf<ByteArray>()
        while (at < end) {
          val length = u32(at)
          units += bytes.copyOfRange(at + 4, at + 4 + length)
          at += 4 + length
        }
        annexB(units)
      }
    }
  }
}

private fun annexB(units: List<ByteArray>): ByteArray =
  units.fold(ByteArray(0)) { stream, unit -> stream + byteArrayOf(0, 0, 0, 1) + unit }

private fun hex(text: String): ByteArray = text.hexToByteArray()

private fun types(stream: ByteArray): List<Pair<Int, Int>> =
  (0 until stream.size - 4)
    .filter { stream[it].toInt() == 0 && stream[it + 1].toInt() == 0 && stream[it + 2].toInt() == 1 }
    .map { at ->
      val first = stream[at + 3].toInt()
      val second = stream[at + 4].toInt() and 0xFF
      ((first shr 1) and 0x3F) to (((first and 1) shl 5) or (second shr 3))
    }
