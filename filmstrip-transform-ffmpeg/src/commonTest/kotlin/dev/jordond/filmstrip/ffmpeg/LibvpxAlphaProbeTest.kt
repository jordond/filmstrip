package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.probe.libvpxAlphaDecoder
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseLayerRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseMediaInfo
import dev.jordond.filmstrip.ffmpeg.internal.probe.withLibvpxAlpha
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.parseNameListing
import dev.jordond.filmstrip.media.CodecKind
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class LibvpxAlphaProbeTest {
  @Test
  fun `a vp9 stream tagged alpha_mode reads alpha when libvpx-vp9 is listed`() {
    val kind = CodecKind.Vp9

    read(codec = "vp9", tagged = true, decoders = setOf(libvpxAlphaDecoder(kind).shouldNotBeNull())) shouldBe true
  }

  @Test
  fun `a vp9 stream tagged alpha_mode reads opaque when libvpx-vp9 is not listed`() {
    read(codec = "vp9", tagged = true, decoders = setOf("vp9", "libvpx")) shouldBe false
    read(codec = "vp9", tagged = true, decoders = emptySet()) shouldBe false
  }

  @Test
  fun `a vp8 stream tagged alpha_mode reads alpha through libvpx and not through libvpx-vp9`() {
    read(codec = "vp8", tagged = true, decoders = setOf(libvpxAlphaDecoder(CodecKind.Vp8).shouldNotBeNull())) shouldBe
      true
    read(codec = "vp8", tagged = true, decoders = setOf(libvpxAlphaDecoder(CodecKind.Vp9).shouldNotBeNull())) shouldBe
      false
  }

  @Test
  fun `a stream without the tag or with it off reads opaque`() {
    val everything = setOf("libvpx", "libvpx-vp9")

    read(codec = "vp9", tagged = false, decoders = everything) shouldBe false
    read(codec = "vp9", tagged = true, mode = "0", decoders = everything) shouldBe false
  }

  @Test
  fun `a codec libvpx does not decode reads opaque with the tag on`() {
    val everything = setOf("libvpx", "libvpx-vp9", "h264", "hevc")

    read(codec = "h264", tagged = true, decoders = everything) shouldBe false
    read(codec = "hevc", tagged = true, decoders = everything) shouldBe false
    libvpxAlphaDecoder(CodecKind.H264).shouldBeNull()
    libvpxAlphaDecoder(CodecKind.Hevc).shouldBeNull()
  }

  @Test
  fun `a decoders listing names libvpx-vp9 and libvpx`() {
    val listing =
      "Decoders:\n V..... = Video\n ------\n VFS..D vp9                  Google VP9\n" +
        " V....D libvpx               libvpx VP8 (codec vp8)\n V....D libvpx-vp9           libvpx VP9 (codec vp9)\n"

    toolchain(parseNameListing(listing)).let {
      it.hasDecoder(libvpxAlphaDecoder(CodecKind.Vp9).shouldNotBeNull()) shouldBe true
      it.hasDecoder(libvpxAlphaDecoder(CodecKind.Vp8).shouldNotBeNull()) shouldBe true
      it.hasDecoder("libvpx-vp10") shouldBe false
    }
  }

  @Test
  fun `the layer read counts the views and the alpha tag of the first video stream`() {
    parseLayerRead(probe("vp9", true, "1")).shouldNotBeNull().alphaMode shouldBe true
    parseLayerRead(probe("vp9", false)).shouldNotBeNull().alphaMode shouldBe false
    parseLayerRead("[FORMAT]\nduration=1.0\n[/FORMAT]").shouldBeNull()
  }

  private fun read(
    codec: String,
    tagged: Boolean,
    mode: String = "1",
    decoders: Set<String>,
  ): Boolean {
    val output = probe(codec, tagged, mode)
    val info = parseMediaInfo(output).shouldNotBeNull()
    info.video.shouldNotBeNull().hasAlpha shouldBe false

    return info
      .withLibvpxAlpha(parseLayerRead(output), toolchain(decoders))
      .video
      .shouldNotBeNull()
      .hasAlpha
  }

  private fun probe(
    codec: String,
    tagged: Boolean,
    mode: String = "1",
  ): String =
    "[STREAM]\ncodec_name=$codec\ncodec_type=video\nwidth=64\nheight=64\npix_fmt=yuv420p\navg_frame_rate=30/1\n" +
      (if (tagged) "TAG:alpha_mode=$mode\n" else "") +
      "[/STREAM]\n[FORMAT]\nformat_name=matroska,webm\nduration=1.000000\n[/FORMAT]\n"

  private fun toolchain(decoders: Set<String>): Toolchain =
    Toolchain(
      ffmpeg = "ffmpeg",
      ffprobe = "ffprobe",
      version = FfmpegVersion(banner = "ffmpeg version 8.0.1", major = 8, minor = 0),
      filters = emptySet(),
      encoders = emptySet(),
      decoders = decoders,
    )
}
