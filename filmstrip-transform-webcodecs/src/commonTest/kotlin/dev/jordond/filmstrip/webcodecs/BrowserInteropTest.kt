package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.negotiation.carries
import dev.jordond.filmstrip.transform.internal.negotiation.pickCarrying
import dev.jordond.filmstrip.webcodecs.internal.interop.BROWSER_CONTAINERS
import dev.jordond.filmstrip.webcodecs.internal.interop.HDR_VP9_CODEC
import dev.jordond.filmstrip.webcodecs.internal.interop.mimeTypeOf
import dev.jordond.filmstrip.webcodecs.internal.interop.muxAudioCodecKey
import dev.jordond.filmstrip.webcodecs.internal.interop.muxCodecKey
import dev.jordond.filmstrip.webcodecs.internal.interop.webCodecString
import dev.jordond.filmstrip.webcodecs.internal.interop.webmLimit
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

class BrowserInteropTest {
  @Test
  fun `only vp8 routes to webm where mp4 carries the rest`() {
    pickOf(VideoCodec.Vp8) shouldBe Container.WebM
    pickOf(VideoCodec.Vp9) shouldBe Container.Mp4
    pickOf(VideoCodec.Av1) shouldBe Container.Mp4
    pickOf(VideoCodec.H264) shouldBe Container.Mp4
    pickOf(VideoCodec.Hevc) shouldBe Container.Mp4
  }

  @Test
  fun `every browser pick is a container that carries the codec`() {
    VideoCodec.entries.filter { it != VideoCodec.Auto && it != VideoCodec.MatchSource }.forEach { codec ->
      pickOf(codec).carries(codec) shouldBe true
    }
  }

  @Test
  fun `vp8 and av1 name their own codec strings`() {
    webCodecString(VideoCodec.Vp8, Size(1280, 720)) shouldBe "vp8"
    webCodecString(VideoCodec.Av1, Size(1280, 720), frameRate = FrameRate.of(30)) shouldBe "av01.0.05M.08"
  }

  @Test
  fun `an av1 level is the lowest the size and the display rate both fit`() {
    av1Level(1280, 720, 30) shouldBe "av01.0.05M.08"
    av1Level(1920, 1080, 30) shouldBe "av01.0.08M.08"
    av1Level(1920, 1080, 60) shouldBe "av01.0.09M.08"
    av1Level(3840, 2160, 30) shouldBe "av01.0.12M.08"
    av1Level(3840, 2160, 60) shouldBe "av01.0.13M.08"
    av1Level(854, 480, 30) shouldBe "av01.0.04M.08"
    av1Level(426, 240, 30) shouldBe "av01.0.00M.08"
  }

  @Test
  fun `an av1 level rises with the rate at one size`() {
    av1Level(1280, 720, 24) shouldBe "av01.0.05M.08"
    av1Level(1280, 720, 60) shouldBe "av01.0.08M.08"
  }

  @Test
  fun `an hdr av1 encode is refused rather than named`() {
    assertFailsWith<IllegalStateException> { webCodecString(VideoCodec.Av1, Size(1280, 720), hdr = true) }
    assertFailsWith<IllegalStateException> { webCodecString(VideoCodec.Vp8, Size(1280, 720), hdr = true) }
  }

  @Test
  fun `an hdr vp9 encode names the ten-bit profile`() {
    webCodecString(VideoCodec.Vp9, Size(1280, 720)) shouldBe "vp09.00.10.08"
    webCodecString(VideoCodec.Vp9, Size(1280, 720), hdr = true) shouldBe HDR_VP9_CODEC
  }

  @Test
  fun `a codec with no ten-bit browser encoder refuses an hdr string rather than lying`() {
    assertFailsWith<IllegalStateException> { webCodecString(VideoCodec.H264, Size(1280, 720), hdr = true) }
    assertFailsWith<IllegalStateException> { webCodecString(VideoCodec.Hevc, Size(1280, 720), hdr = true) }
  }

  @Test
  fun `vp8 and av1 name their mux keys`() {
    muxCodecKey(VideoCodec.Vp8) shouldBe "vp8"
    muxCodecKey(VideoCodec.Av1) shouldBe "av1"
  }

  @Test
  fun `an hdr vp9 encode and an sdr one both land in mp4`() {
    pickOf(VideoCodec.Vp9, AudioCodec.Opus, hdr = false) shouldBe Container.Mp4
    pickOf(VideoCodec.Vp9, AudioCodec.Opus, hdr = true) shouldBe Container.Mp4
  }

  @Test
  fun `the browser limit is read by the shared pick for encodes and copies`() {
    BROWSER_CONTAINERS.limit(Container.WebM, VideoCodec.Vp9, AudioCodec.Opus, true) shouldNotBe null
    BROWSER_CONTAINERS.limit(Container.WebM, VideoCodec.Vp9, AudioCodec.Opus, false) shouldBe null
    BROWSER_CONTAINERS.limit(Container.Mp4, VideoCodec.Vp9, AudioCodec.Opus, true) shouldBe null
  }

  @Test
  fun `the browser copies into every container it writes`() {
    BROWSER_CONTAINERS.copies shouldBe setOf(Container.Mp4, Container.Mov, Container.WebM)
    BROWSER_CONTAINERS.writes shouldBe BROWSER_CONTAINERS.copies
  }

  @Test
  fun `each container names its mime type`() {
    mimeTypeOf(Container.Mp4, hasVideo = true) shouldBe "video/mp4"
    mimeTypeOf(Container.Mov, hasVideo = true) shouldBe "video/quicktime"
    mimeTypeOf(Container.WebM, hasVideo = true) shouldBe "video/webm"
    mimeTypeOf(Container.Mp4, hasVideo = false) shouldBe "audio/mp4"
    mimeTypeOf(Container.WebM, hasVideo = false) shouldBe "audio/webm"
  }

  @Test
  fun `a file with no video track follows what carries its audio`() {
    pickOf(null, AudioCodec.Opus) shouldBe Container.Mp4
    pickOf(null, AudioCodec.Aac) shouldBe Container.Mp4
    pickOf(null, AudioCodec.Vorbis) shouldBe Container.WebM
    pickOf(null) shouldBe Container.Mp4
  }

  @Test
  fun `webm is limited for hdr vp9 alone`() {
    webmLimit(Container.WebM, VideoCodec.Vp9, AudioCodec.Opus, hdr = true) shouldNotBe null
    webmLimit(Container.WebM, VideoCodec.Vp9, AudioCodec.Opus, hdr = false) shouldBe null
    webmLimit(Container.Mp4, VideoCodec.Vp9, AudioCodec.Opus, hdr = true) shouldBe null
    webmLimit(Container.WebM, VideoCodec.Av1, AudioCodec.Opus, hdr = true) shouldBe null
  }

  @Test
  fun `each browser audio codec has its mediabunny key`() {
    muxAudioCodecKey(AudioCodec.Aac) shouldBe "aac"
    muxAudioCodecKey(AudioCodec.Opus) shouldBe "opus"
    assertFailsWith<IllegalStateException> { muxAudioCodecKey(AudioCodec.Flac) }
  }

  private fun pickOf(
    video: VideoCodec?,
    audio: AudioCodec = AudioCodec.None,
    hdr: Boolean = false,
  ): Container = pickCarrying(BROWSER_CONTAINERS, video, audio, hdr)

  private fun av1Level(
    width: Int,
    height: Int,
    rate: Int,
  ): String = webCodecString(VideoCodec.Av1, Size(width, height), frameRate = FrameRate.of(rate))
}
