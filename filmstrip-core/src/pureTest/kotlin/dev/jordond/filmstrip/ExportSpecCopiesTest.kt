package dev.jordond.filmstrip

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class ExportSpecCopiesTest {
  private val exportSpec =
    ExportSpec(
      720,
      VideoRate.Fixed(Bitrate.mbps(3)),
      VideoCodec.Hevc,
      AudioCodec.Aac,
      Bitrate.kbps(160),
      FrameRate.of(24),
      Container.Mov,
      HdrMode.KeepHdr,
      true,
      2.seconds,
    )

  @Test
  fun exportSpecCopiesChangeOneFieldEach() {
    val s = exportSpec
    copiesOf(
      s,
      s.withHeightPx(null) to
        ExportSpec(
          null,
          s.videoRate,
          s.videoCodec,
          s.audioCodec,
          s.audioBitrate,
          s.frameRate,
          s.container,
          s.hdr,
          s.strict,
          s.keyFrameInterval,
        ),
      s.withVideoRate(VideoRate.Quality(VideoQuality.Medium)) to
        ExportSpec(
          s.heightPx,
          VideoRate.Quality(VideoQuality.Medium),
          s.videoCodec,
          s.audioCodec,
          s.audioBitrate,
          s.frameRate,
          s.container,
          s.hdr,
          s.strict,
          s.keyFrameInterval,
        ),
      s.withVideoCodec(VideoCodec.H264) to
        ExportSpec(
          s.heightPx,
          s.videoRate,
          VideoCodec.H264,
          s.audioCodec,
          s.audioBitrate,
          s.frameRate,
          s.container,
          s.hdr,
          s.strict,
          s.keyFrameInterval,
        ),
      s.withAudioCodec(AudioCodec.Auto) to
        ExportSpec(
          s.heightPx,
          s.videoRate,
          s.videoCodec,
          AudioCodec.Auto,
          s.audioBitrate,
          s.frameRate,
          s.container,
          s.hdr,
          s.strict,
          s.keyFrameInterval,
        ),
      s.withFrameRate(FrameRate.of(60)) to
        ExportSpec(
          s.heightPx,
          s.videoRate,
          s.videoCodec,
          s.audioCodec,
          s.audioBitrate,
          FrameRate.of(60),
          s.container,
          s.hdr,
          s.strict,
          s.keyFrameInterval,
        ),
      s.withContainer(Container.WebM) to
        ExportSpec(
          s.heightPx,
          s.videoRate,
          s.videoCodec,
          s.audioCodec,
          s.audioBitrate,
          s.frameRate,
          Container.WebM,
          s.hdr,
          s.strict,
          s.keyFrameInterval,
        ),
      s.withHdr(HdrMode.ToneMapToSdr) to
        ExportSpec(
          s.heightPx,
          s.videoRate,
          s.videoCodec,
          s.audioCodec,
          s.audioBitrate,
          s.frameRate,
          s.container,
          HdrMode.ToneMapToSdr,
          s.strict,
          s.keyFrameInterval,
        ),
      s.withStrict(false) to
        ExportSpec(
          s.heightPx,
          s.videoRate,
          s.videoCodec,
          s.audioCodec,
          s.audioBitrate,
          s.frameRate,
          s.container,
          s.hdr,
          false,
          s.keyFrameInterval,
        ),
      s.withKeyFrameInterval(null) to
        ExportSpec(
          s.heightPx,
          s.videoRate,
          s.videoCodec,
          s.audioCodec,
          s.audioBitrate,
          s.frameRate,
          s.container,
          s.hdr,
          s.strict,
          null,
        ),
      s.withAudioBitrate(null) to
        ExportSpec(
          s.heightPx,
          s.videoRate,
          s.videoCodec,
          s.audioCodec,
          null,
          s.frameRate,
          s.container,
          s.hdr,
          s.strict,
          s.keyFrameInterval,
        ),
    )
  }

  @Test
  fun presetsCopyLikeAnyOtherSpec() {
    ExportSpec.Upload.withHeightPx(720) shouldBe
      ExportSpec(
        heightPx = 720,
        videoRate = VideoRate.Fixed(Bitrate.mbps(4)),
        videoCodec = VideoCodec.H264,
        hdr = HdrMode.ToneMapToSdr,
      )
    ExportSpec.Upload.heightPx shouldBe 1080
  }
}

/**
 * Asserts each copy in [rows] equals its expected value and differs from [receiver], and that [receiver] is unchanged.
 */
internal fun <T> copiesOf(
  receiver: T,
  vararg rows: Pair<T, T>,
) {
  val before = receiver.toString()
  rows.forEach { (copy, expected) ->
    copy shouldBe expected
    (copy == receiver) shouldBe false
  }
  receiver.toString() shouldBe before
}
