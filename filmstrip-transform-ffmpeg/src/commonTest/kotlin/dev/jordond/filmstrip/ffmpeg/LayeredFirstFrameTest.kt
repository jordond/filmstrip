package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.probe.FFMPEG_VIDEOTOOLBOX_ALPHA_LIMIT
import dev.jordond.filmstrip.ffmpeg.internal.probe.FirstFrame
import dev.jordond.filmstrip.ffmpeg.internal.probe.ffmpegMissesVideoToolboxAlphaFix
import dev.jordond.filmstrip.ffmpeg.internal.probe.layeredFirstFrameArguments
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseLayerRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseLayeredFirstFrame
import dev.jordond.filmstrip.ffmpeg.internal.probe.undecodableSource
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import dev.jordond.filmstrip.internal.undecodableSource as plainUndecodableSource

class LayeredFirstFrameTest {
  @Test
  fun `a layered decode that ends on yuva420p reads as alpha on 8_0_1 and on 9_1`() {
    parseLayeredFirstFrame("", showinfo("yuva420p", "0x757e94003900")) shouldBe FirstFrame.DecodesWithAlpha
    parseLayeredFirstFrame("", showinfo("yuva420p", "0x75e1025500")) shouldBe FirstFrame.DecodesWithAlpha
  }

  @Test
  fun `a layered decode that ends on yuv420p decodes without alpha`() {
    parseLayeredFirstFrame("", showinfo("yuv420p", "0x757e94003900")) shouldBe FirstFrame.Decodes
  }

  @Test
  fun `a layered decode with no format line is damaged`() {
    parseLayeredFirstFrame("", "[hevc @ 0x1] Error submitting packet to decoder\n") shouldBe FirstFrame.Damaged
    parseLayeredFirstFrame("", "") shouldBe FirstFrame.Damaged
  }

  @Test
  fun `a build with no hevc decoder is a missing decoder`() {
    parseLayeredFirstFrame("", "Decoder (codec hevc) not found for input stream #0:0\n") shouldBe FirstFrame.NoDecoder
  }

  @Test
  fun `the layered decode asks ffmpeg for one frame through showinfo`() {
    val arguments = layeredFirstFrameArguments(toolchain(8, 1), "/clip.mov")

    arguments.first() shouldBe "ffmpeg"
    arguments.zipWithNext().contains("-i" to "/clip.mov") shouldBe true
    arguments.zipWithNext().contains("-vf" to "showinfo") shouldBe true
    arguments.zipWithNext().contains("-frames:v" to "1") shouldBe true
  }

  @Test
  fun `two view ids count as two views and an empty value as none`() {
    parseLayerRead(probe("view_ids_available=0,0")).shouldNotBeNull().viewCount shouldBe 2
    parseLayerRead(probe("view_ids_available=")).shouldNotBeNull().viewCount shouldBe 0
    parseLayerRead(probe("")).shouldNotBeNull().viewCount shouldBe 0
  }

  @Test
  fun `a layered failure below 9_0 appends the videotoolbox limit and at 9_0 stays plain`() {
    val plain = plainUndecodableSource(SOURCE).message

    undecodableSource(SOURCE, layered = true, version = FfmpegVersion("ffmpeg version 8.1", 8, 1)).message.let {
      it shouldContain plain
      it shouldContain FFMPEG_VIDEOTOOLBOX_ALPHA_LIMIT
    }
    undecodableSource(SOURCE, layered = true, version = FfmpegVersion("ffmpeg version 9.0", 9, 0)).message shouldBe
      plain
  }

  @Test
  fun `a plain failure at 8_1 stays plain`() {
    val message =
      undecodableSource(
        SOURCE,
        layered = false,
        version = FfmpegVersion("ffmpeg version 8.1", 8, 1),
      ).message

    message shouldBe plainUndecodableSource(SOURCE).message
    message shouldNotContain FFMPEG_VIDEOTOOLBOX_ALPHA_LIMIT
  }

  @Test
  fun `only a version with a major below the fix misses it`() {
    ffmpegMissesVideoToolboxAlphaFix(FfmpegVersion("ffmpeg version 8.0.1", 8, 0)) shouldBe true
    ffmpegMissesVideoToolboxAlphaFix(FfmpegVersion("ffmpeg version 9.1", 9, 1)) shouldBe false
    ffmpegMissesVideoToolboxAlphaFix(FfmpegVersion("N-123", null, null, 62, 3)) shouldBe false
  }

  private fun showinfo(
    format: String,
    address: String,
  ): String =
    "Stream #0:0[0x1]: Video: hevc (Main) (hvc1 / 0x31637668), yuv420p(tv, bt709/unknown/unknown, progressive), " +
      "128x64\n[Parsed_showinfo_0 @ $address] n:   0 pts:      0 pts_time:0       duration:    512 " +
      "duration_time:0.0333333 fmt:$format cl:left sar:1/1 s:128x64 i:P iskey:1 type:I checksum:508ABEEC\n"

  private fun probe(views: String): String =
    "[STREAM]\ncodec_name=hevc\ncodec_type=video\nwidth=128\nheight=64\npix_fmt=yuv420p\n" +
      (if (views.isEmpty()) "" else "$views\n") +
      "[/STREAM]\n[FORMAT]\nformat_name=mov\nduration=1.0\n[/FORMAT]\n"

  private fun toolchain(
    major: Int,
    minor: Int,
  ): Toolchain =
    Toolchain(
      ffmpeg = "ffmpeg",
      ffprobe = "ffprobe",
      version = FfmpegVersion("ffmpeg version $major.$minor", major, minor),
      filters = emptySet(),
      encoders = emptySet(),
    )

  private companion object {
    const val SOURCE = "clip.mov"
  }
}
