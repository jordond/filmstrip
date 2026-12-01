package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.webcodecs.internal.interop.HDR_VP9_CODEC
import dev.jordond.filmstrip.webcodecs.internal.interop.containerFor
import dev.jordond.filmstrip.webcodecs.internal.interop.muxAudioCodecKey
import dev.jordond.filmstrip.webcodecs.internal.interop.muxCodecKey
import dev.jordond.filmstrip.webcodecs.internal.interop.webCodecString
import dev.jordond.filmstrip.webcodecs.internal.interop.webmLimit
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * The pure codec-string and container lookups [webCodecString], [muxCodecKey], [muxAudioCodecKey], [containerFor]
 * and [webmLimit] drive, without a browser encoder or a wired-up pipeline behind them.
 */
class BrowserInteropTest {
  @Test
  fun `vp8 and av1 route to webm alongside vp9`() {
    containerFor(VideoCodec.Vp8) shouldBe Container.WebM
    containerFor(VideoCodec.Vp9) shouldBe Container.WebM
    containerFor(VideoCodec.Av1) shouldBe Container.WebM
  }

  @Test
  fun `h264 and hevc route to mp4`() {
    containerFor(VideoCodec.H264) shouldBe Container.Mp4
    containerFor(VideoCodec.Hevc) shouldBe Container.Mp4
  }

  @Test
  fun `a codec the ladder never encodes refuses a codec string rather than guessing one`() {
    assertFailsWith<IllegalStateException> { webCodecString(VideoCodec.Vp8, Size(1280, 720)) }
    assertFailsWith<IllegalStateException> { webCodecString(VideoCodec.Av1, Size(1280, 720)) }
  }

  // A profile carries the bit depth, so a grade that reaches the encoder has to change the string.
  // Handing back the 8-bit one would write an SDR stream into a file tagged BT.2020.
  @Test
  fun `an hdr vp9 encode names the ten-bit profile`() {
    webCodecString(VideoCodec.Vp9, Size(1280, 720)) shouldBe "vp09.00.10.08"
    webCodecString(VideoCodec.Vp9, Size(1280, 720), hdr = true) shouldBe HDR_VP9_CODEC
  }

  // The HDR ladder never picks either, so the 8-bit strings they resolve to can never carry a grade.
  @Test
  fun `a codec with no ten-bit browser encoder refuses an hdr string rather than lying`() {
    assertFailsWith<IllegalStateException> { webCodecString(VideoCodec.H264, Size(1280, 720), hdr = true) }
    assertFailsWith<IllegalStateException> { webCodecString(VideoCodec.Hevc, Size(1280, 720), hdr = true) }
  }

  @Test
  fun `a codec the ladder never encodes refuses a mux key rather than guessing one`() {
    assertFailsWith<IllegalStateException> { muxCodecKey(VideoCodec.Vp8) }
    assertFailsWith<IllegalStateException> { muxCodecKey(VideoCodec.Av1) }
  }

  // Both containers carry a complete color tag, but mediabunny rewrites the WebM VP9 frame
  // header's color space bits from a map with no BT.2020 entry and writes zero there. The mp4
  // muxer leaves the encoder's own header alone, so a grade goes in mp4 whatever SDR VP9 does.
  @Test
  fun `an hdr vp9 encode routes to mp4 where an sdr one stays in webm`() {
    containerFor(VideoCodec.Vp9, hdr = false) shouldBe Container.WebM
    containerFor(VideoCodec.Vp9, hdr = true) shouldBe Container.Mp4
  }

  @Test
  fun `a file with no video track follows its audio`() {
    containerFor(null, AudioCodec.Opus) shouldBe Container.WebM
    containerFor(null, AudioCodec.Aac) shouldBe Container.Mp4
    containerFor(null) shouldBe Container.Mp4
  }

  // mediabunny drops the HDR color space from WebM VP9 frames, so only that pairing is limited.
  @Test
  fun `webm is limited for hdr vp9 alone`() {
    webmLimit(Container.WebM, VideoCodec.Vp9, hdr = true) shouldNotBe null
    webmLimit(Container.WebM, VideoCodec.Vp9, hdr = false) shouldBe null
    webmLimit(Container.Mp4, VideoCodec.Vp9, hdr = true) shouldBe null
    webmLimit(Container.WebM, VideoCodec.Av1, hdr = true) shouldBe null
  }

  @Test
  fun `each browser audio codec has its mediabunny key`() {
    muxAudioCodecKey(AudioCodec.Aac) shouldBe "aac"
    muxAudioCodecKey(AudioCodec.Opus) shouldBe "opus"
    assertFailsWith<IllegalStateException> { muxAudioCodecKey(AudioCodec.Flac) }
  }
}
