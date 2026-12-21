package dev.jordond.filmstrip.export

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.FrameRate
import kotlin.time.Duration

/**
 * What the output should look like.
 *
 * Separate from [Composition] so one edit can be exported several ways. A 1080p upload and a
 * 480p preview share a composition and differ only here.
 *
 * @property heightPx The most the output can be tall, in pixels. Width follows from the composition's aspect. A height
 * below the composition's own scales it down, and one at or above it keeps the composition's height, so a frame is
 * never scaled up. A composition framed by a still or by an [dev.jordond.filmstrip.edit.OutputFrame.Fixed] takes this
 * height as it is, up or down. Null keeps the composition's own height, and it is positive otherwise. The
 * composition's own frame is the one its [dev.jordond.filmstrip.edit.Composition.frame] sets, then the composition's
 * geometry. A height here alone does not make that frame independent of the first clip, because it never scales up, so
 * use `OutputFrame.Fixed` for one size whichever clip is first.
 * @property videoRate How the video bitrate is picked. [VideoRate.Auto] runs a transcode at [VideoQuality.High] and is
 * the only choice that leaves a stream copy open.
 * @property videoCodec The codec to encode video with.
 * @property audioCodec The codec to encode audio with.
 * @property audioBitrate The audio bitrate to encode at, held to the range the codec takes, or null to let filmstrip
 * pick one from the channel count and the video tier. Setting one blocks a stream copy. Positive when set.
 * @property frameRate Output frame rate, or null to keep the source's.
 * @property container The file format to write, or null to let the backend pick the one it writes for the codecs it
 * encodes. A backend that does not write it, or a codec named outright that it cannot carry, refuses the export. A
 * codec left on auto is picked among those it carries. The sink's name plays no part.
 * @property hdr What to do about high dynamic range.
 * @property strict Fail rather than accept a fallback. False by default: fall back, and report every adjustment. Set it
 * when a bitrate or a codec requirement is non-negotiable. A tone map on a curve that departs from the one the
 * other backends run counts as a fallback too, so a strict tone mapped export on such an engine is refused, even with
 * [HdrMode.ToneMapToSdr] asked for. Only what the plan can see is refused. Some adjustments only show once the export
 * runs, such as media3 picking an encoder that writes another color space. Those reach
 * [ExportStatus.Success.adjustments] after a plan that said [Verdict.Capable], and strict cannot refuse them.
 * @property keyFrameInterval The longest the encoder goes between two key frames, or null for one second. A shorter
 * interval makes seeking in the written file cheaper and the file larger. It rounds to a whole number of frames, and
 * [OutputFormat.keyFrameSpacing] says how many. A stream copy keeps the source's own key frames, so the interval
 * neither applies to one nor blocks it. Positive when set.
 * @throws IllegalArgumentException when [heightPx], [audioBitrate] or [keyFrameInterval] is set to zero or less.
 */
@Immutable
@Poko
public class ExportSpec(
  public val heightPx: Int? = null,
  public val videoRate: VideoRate = VideoRate.Auto,
  public val videoCodec: VideoCodec = VideoCodec.Auto,
  public val audioCodec: AudioCodec = AudioCodec.Auto,
  public val audioBitrate: Bitrate? = null,
  public val frameRate: FrameRate? = null,
  public val container: Container? = null,
  public val hdr: HdrMode = HdrMode.Auto,
  public val strict: Boolean = false,
  public val keyFrameInterval: Duration? = null,
) {
  init {
    require(heightPx == null || heightPx > 0) { "An export height has to be positive or null, got $heightPx." }
    require(audioBitrate == null || audioBitrate.bitsPerSecond > 0) {
      "An audio bitrate has to be positive or null, got $audioBitrate."
    }
    require(keyFrameInterval == null || keyFrameInterval > Duration.ZERO) {
      "A key frame interval has to be positive or null, got $keyFrameInterval."
    }
  }

  /**
   * A copy at most [heightPx] tall, or at the composition's own height when null.
   */
  public fun withHeightPx(heightPx: Int?): ExportSpec = copy(heightPx = heightPx)

  /**
   * A copy that picks its video bitrate through [videoRate].
   */
  public fun withVideoRate(videoRate: VideoRate): ExportSpec = copy(videoRate = videoRate)

  /**
   * A copy that encodes video with [videoCodec].
   */
  public fun withVideoCodec(videoCodec: VideoCodec): ExportSpec = copy(videoCodec = videoCodec)

  /**
   * A copy that encodes audio with [audioCodec].
   */
  public fun withAudioCodec(audioCodec: AudioCodec): ExportSpec = copy(audioCodec = audioCodec)

  /**
   * A copy that encodes audio at [audioBitrate], or at a rate filmstrip picks when null.
   */
  public fun withAudioBitrate(audioBitrate: Bitrate?): ExportSpec = copy(audioBitrate = audioBitrate)

  /**
   * A copy at a different frame rate, or the source's own when null.
   */
  public fun withFrameRate(frameRate: FrameRate?): ExportSpec = copy(frameRate = frameRate)

  /**
   * A copy written in [container], or in the one the backend picks when null.
   */
  public fun withContainer(container: Container?): ExportSpec = copy(container = container)

  /**
   * A copy that handles high dynamic range with [hdr].
   */
  public fun withHdr(hdr: HdrMode): ExportSpec = copy(hdr = hdr)

  /**
   * A copy that fails rather than falls back when [strict] is true.
   */
  public fun withStrict(strict: Boolean): ExportSpec = copy(strict = strict)

  /**
   * A copy with a different longest gap between key frames, or one second when null.
   */
  public fun withKeyFrameInterval(keyFrameInterval: Duration?): ExportSpec = copy(keyFrameInterval = keyFrameInterval)

  private fun copy(
    heightPx: Int? = this.heightPx,
    videoRate: VideoRate = this.videoRate,
    videoCodec: VideoCodec = this.videoCodec,
    audioCodec: AudioCodec = this.audioCodec,
    audioBitrate: Bitrate? = this.audioBitrate,
    frameRate: FrameRate? = this.frameRate,
    container: Container? = this.container,
    hdr: HdrMode = this.hdr,
    strict: Boolean = this.strict,
    keyFrameInterval: Duration? = this.keyFrameInterval,
  ): ExportSpec =
    ExportSpec(
      heightPx,
      videoRate,
      videoCodec,
      audioCodec,
      audioBitrate,
      frameRate,
      container,
      hdr,
      strict,
      keyFrameInterval,
    )

  public companion object {
    /**
     * A preset for sharing online. It asks for at most 1080p at 4 Mbps in H.264, tone mapped to SDR. Audio codec and
     * frame rate are left to filmstrip.
     */
    public val Upload: ExportSpec =
      ExportSpec(
        heightPx = 1080,
        videoRate = VideoRate.Fixed(Bitrate.mbps(4)),
        videoCodec = VideoCodec.H264,
        hdr = HdrMode.ToneMapToSdr,
      )

    /**
     * A preset for sending in a message, small enough to travel. It asks for at most 720p at 2 Mbps in H.264 with
     * AAC audio, tone mapped to SDR. Frame rate is left to filmstrip.
     */
    public val Share: ExportSpec =
      ExportSpec(
        heightPx = 720,
        videoRate = VideoRate.Fixed(Bitrate.mbps(2)),
        videoCodec = VideoCodec.H264,
        audioCodec = AudioCodec.Aac,
        hdr = HdrMode.ToneMapToSdr,
      )

    /**
     * A preset for keeping a copy at full size. It encodes HEVC with AAC audio and keeps an HDR grade, refusing an HDR
     * source on a device that cannot keep it. Height, frame rate and bitrate are left to filmstrip, which encodes at
     * [VideoQuality.High] through [VideoRate.Auto].
     */
    public val Archive: ExportSpec =
      ExportSpec(
        videoCodec = VideoCodec.Hevc,
        audioCodec = AudioCodec.Aac,
        hdr = HdrMode.KeepHdr,
      )

    /**
     * A preset that stays as close to the source as the edit allows. It encodes with the first clip's own codec,
     * through [VideoCodec.MatchSource], and leaves everything else to filmstrip. Naming no size, rate or bitrate, it
     * keeps a stream copy open to an edit that could otherwise take one.
     */
    public val Original: ExportSpec = ExportSpec(videoCodec = VideoCodec.MatchSource)
  }
}

/**
 * What to do about high dynamic range.
 *
 * Resolved once, up front, and the resolved mode is used by both the preview and the export, so the
 * grade a user looks at is the grade they get. A preview reads it off
 * [dev.jordond.filmstrip.player.PlayerConfig.exportSpec].
 */
public enum class HdrMode {
  /**
   * Keep HDR if the device can encode it, otherwise tone-map and report the adjustment.
   */
  Auto,

  /**
   * Keep HDR, and refuse the export if the device cannot.
   */
  KeepHdr,

  /**
   * Always tone-map to SDR.
   */
  ToneMapToSdr,
}
