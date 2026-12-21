package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.effect.fullChromaFormat
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FFMPEG_ENCODERS
import dev.jordond.filmstrip.ffmpeg.internal.lowering.alphaPixelFormat
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

class HdrPixelFormatTripwireTest {
  @Test
  fun `every encoder's hdrPixelFormat has a ten bit alpha spelling`() {
    val formats = hdrFormats()

    formats.isNotEmpty() shouldBe true
    formats.associateWith(::alphaPixelFormat) shouldBe formats.associateWith { TEN_BIT_ALPHA }
  }

  @Test
  fun `every encoder's hdrPixelFormat has a ten bit 4-4-4 spelling with and without alpha`() {
    val formats = hdrFormats()

    formats.isNotEmpty() shouldBe true
    formats.associateWith(::fullChromaFormat) shouldBe formats.associateWith { TEN_BIT_FULL }
    formats.associateWith { fullChromaFormat(alphaPixelFormat(it)) } shouldBe
      formats.associateWith { TEN_BIT_FULL_ALPHA }
  }

  @Test
  fun `an sdr frame widens to eight bit alpha`() {
    alphaPixelFormat("yuv420p") shouldBe "yuva420p"
  }

  @Test
  fun `a format with no alpha spelling fails rather than guessing`() {
    assertFailsWith<IllegalStateException> { alphaPixelFormat("nv12") }
  }

  @Test
  fun `a format with no 4-4-4 spelling fails rather than guessing`() {
    assertFailsWith<IllegalStateException> { fullChromaFormat("nv12") }
  }

  private fun hdrFormats(): List<String> =
    FFMPEG_ENCODERS.values
      .flatten()
      .mapNotNull { it.hdrPixelFormat }
      .distinct()

  private companion object {
    const val TEN_BIT_ALPHA = "yuva420p10le"
    const val TEN_BIT_FULL = "yuv444p10le"
    const val TEN_BIT_FULL_ALPHA = "yuva444p10le"
  }
}
