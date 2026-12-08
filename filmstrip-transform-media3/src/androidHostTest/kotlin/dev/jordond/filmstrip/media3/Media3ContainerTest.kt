package dev.jordond.filmstrip.media3

import androidx.media3.muxer.Mp4Muxer
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.TrackCodec
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.transform.internal.negotiation.carries
import dev.jordond.filmstrip.transform.internal.negotiation.copyContainer
import dev.jordond.filmstrip.transform.internal.negotiation.pickCarrying
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class Media3ContainerTest {
  @Test
  fun `media3 writes and copies into mp4 mov and webm`() {
    MEDIA3_CONTAINERS.writes shouldBe setOf(Container.Mp4, Container.Mov, Container.WebM)
    MEDIA3_CONTAINERS.copies shouldBe setOf(Container.Mp4, Container.Mov, Container.WebM)
    pickCarrying(MEDIA3_CONTAINERS, VideoCodec.Hevc, AudioCodec.Aac, true) shouldBe Container.Mp4
  }

  @Test
  fun `the muxer audio list decides which audio codecs a container limit lets through`() {
    listOf(Container.Mp4, Container.Mov).forEach { container ->
      AudioCodec.entries.forEach { audio ->
        if (!container.carries(audio)) return@forEach
        val mime = carriedMimeOf(audio)
        val limit = media3ContainerLimit(container, VideoCodec.H264, audio, false)
        if (mime == null || mime in Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES) {
          limit.shouldBeNull()
        } else {
          limit.shouldNotBeNull() shouldContain "Mp4Muxer"
        }
      }
    }
  }

  @Test
  fun `mp3 in mp4 is refused naming the muxer while aac and opus pass`() {
    media3ContainerLimit(Container.Mp4, VideoCodec.H264, AudioCodec.Mp3, false).shouldNotBeNull() shouldContain
      "Mp4Muxer"
    media3ContainerLimit(Container.Mp4, VideoCodec.H264, AudioCodec.Aac, false).shouldBeNull()
    media3ContainerLimit(Container.Mp4, VideoCodec.H264, AudioCodec.Opus, false).shouldBeNull()
    media3ContainerLimit(Container.Mov, VideoCodec.H264, AudioCodec.Alac, false).shouldNotBeNull()
  }

  @Test
  fun `an untouched h264 and mp3 source is not copied`() {
    val mp3 = audioTrack(codec = TrackCodec("mp3", CodecKind.Mp3))
    val info = mediaInfo(audioTracks = listOf(mp3))

    copyContainer(ExportSpec(), info, MEDIA3_CONTAINERS, false).shouldBeNull()
  }

  @Test
  fun `an untouched h264 and aac source copies into mp4 and into an asked mov`() {
    val info = mediaInfo()

    copyContainer(ExportSpec(), info, MEDIA3_CONTAINERS, false) shouldBe Container.Mp4
    copyContainer(ExportSpec(container = Container.Mov), info, MEDIA3_CONTAINERS, false) shouldBe Container.Mov
  }

  @Test
  fun `an export with none asked lands in webm only when mp4 cannot carry it`() {
    pickCarrying(MEDIA3_CONTAINERS, VideoCodec.Vp8, AudioCodec.Opus, false) shouldBe Container.WebM
    pickCarrying(MEDIA3_CONTAINERS, VideoCodec.Vp9, AudioCodec.Aac, false) shouldBe Container.Mp4
    pickCarrying(MEDIA3_CONTAINERS, null, AudioCodec.Opus, false) shouldBe Container.Mp4
    Container.WebM.carries(VideoCodec.Vp8) shouldBe true
  }

  @Test
  fun `webmuxer av1 is refused naming the muxer while vp8 and vp9 pass`() {
    media3ContainerLimit(Container.WebM, VideoCodec.Av1, AudioCodec.Opus, false).shouldNotBeNull() shouldContain
      "WebmMuxer"
    media3ContainerLimit(Container.WebM, VideoCodec.Vp9, AudioCodec.Opus, false).shouldBeNull()
    media3ContainerLimit(Container.WebM, VideoCodec.Vp8, AudioCodec.Vorbis, false).shouldBeNull()
    media3ContainerLimit(Container.WebM, null, AudioCodec.Opus, false).shouldBeNull()
  }

  @Test
  fun `an av1 and opus source is not copied into an asked webm`() {
    val av1 = videoTrack(codec = TrackCodec("av01", CodecKind.Av1))
    val opus = audioTrack(codec = TrackCodec("opus", CodecKind.Opus))
    val info = mediaInfo(video = av1, audioTracks = listOf(opus))

    copyContainer(ExportSpec(container = Container.WebM), info, MEDIA3_CONTAINERS, false).shouldBeNull()
  }

  @Test
  fun `a vp9 and opus source copies into webm when asked and into mp4 when none is`() {
    val vp9 = videoTrack(codec = TrackCodec("vp09", CodecKind.Vp9))
    val opus = audioTrack(codec = TrackCodec("opus", CodecKind.Opus))
    val info = mediaInfo(video = vp9, audioTracks = listOf(opus))

    copyContainer(ExportSpec(container = Container.WebM), info, MEDIA3_CONTAINERS, false) shouldBe Container.WebM
    copyContainer(ExportSpec(), info, MEDIA3_CONTAINERS, false) shouldBe Container.Mp4
  }

  @Test
  fun `a turned source asked for webm is not copied`() {
    val info = mediaInfo(video = videoTrack(rotationDegrees = 90))

    copyContainer(ExportSpec(container = Container.WebM), info, MEDIA3_CONTAINERS, false).shouldBeNull()
  }

  @Test
  fun `a non square vp9 and opus source is not copied into webm but still copies into mp4`() {
    val vp9 = videoTrack(codec = TrackCodec("vp09", CodecKind.Vp9), pixelAspectRatio = 4f / 3f)
    val opus = audioTrack(codec = TrackCodec("opus", CodecKind.Opus))
    val info = mediaInfo(video = vp9, audioTracks = listOf(opus))

    copyContainer(ExportSpec(container = Container.WebM), info, MEDIA3_CONTAINERS, false).shouldBeNull()
    copyContainer(ExportSpec(), info, MEDIA3_CONTAINERS, false) shouldBe Container.Mp4
    media3ContainerCopyLimit(Container.WebM, info).shouldNotBeNull() shouldContain "WebmMuxer"
    media3ContainerCopyLimit(Container.Mp4, info).shouldBeNull()
  }

  private fun mediaInfo(
    video: VideoTrackInfo = videoTrack(),
    audioTracks: List<AudioTrackInfo> = listOf(audioTrack()),
  ): MediaInfo = MediaInfo(10.seconds, video, audioTracks, isExportable = true)

  private fun videoTrack(
    codec: TrackCodec = TrackCodec("avc1", CodecKind.H264),
    rotationDegrees: Int = 0,
    pixelAspectRatio: Float = 1f,
  ): VideoTrackInfo =
    VideoTrackInfo(
      codedSize = if (rotationDegrees % 180 == 0) Size(1920, 1080) else Size(1080, 1920),
      displaySize = Size(1920, 1080),
      rotationDegrees = rotationDegrees,
      pixelAspectRatio = pixelAspectRatio,
      frameRate = FrameRate.of(30),
      codec = codec,
      bitDepth = null,
      colorSpace = ColorSpace.Bt709,
      hdrTransfer = null,
      bitrate = Bitrate.mbps(8),
      hasAlpha = false,
    )

  private fun audioTrack(codec: TrackCodec = TrackCodec("mp4a", CodecKind.Aac)): AudioTrackInfo =
    AudioTrackInfo(AudioTrackId(1), codec, 48_000, 2, Bitrate.kbps(128), null, true)
}
