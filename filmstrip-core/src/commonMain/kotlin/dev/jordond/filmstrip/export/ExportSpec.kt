package dev.jordond.filmstrip.export

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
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
 * @property bitrate The video bitrate to aim for, or null to let filmstrip pick one from [quality].
 * @property quality The quality tier filmstrip picks a bitrate from, or null for [VideoQuality.High] on a transcode.
 * Setting both this and [bitrate] is refused. Either one also blocks a stream copy.
 * @property videoCodec The codec to encode video with.
 * @property audioCodec The codec to encode audio with.
 * @property frameRate Output frame rate, or null to keep the source's. Positive when set.
 * @property hdr What to do about high dynamic range.
 * @property strict Fail rather than accept a fallback. False by default: fall back, and report every adjustment. Set it
 * when a byte budget or a codec requirement is non-negotiable. A tone map on a curve that departs from the one the
 * other backends run counts as a fallback too, so a strict tone mapped export on such an engine is refused, even with
 * [HdrMode.ToneMapToSdr] asked for. Only what the plan can see is refused. Some adjustments only show once the export
 * runs, such as media3 picking an encoder that writes another color space. Those reach
 * [ExportStatus.Success.adjustments] after a plan that said [Verdict.Capable], and strict cannot refuse them.
 * @property keyFrameInterval The longest the encoder goes between two key frames, or null for one second. A shorter
 * interval makes seeking in the written file cheaper and the file larger. It rounds to a whole number of frames, and
 * [OutputFormat.keyFrameSpacing] says how many. A stream copy keeps the source's own key frames, so the interval
 * neither applies to one nor blocks it. Positive when set.
 * @throws IllegalArgumentException when [heightPx], [frameRate] or [keyFrameInterval] is set to zero or less.
 */
@Poko
public class ExportSpec(
  public val heightPx: Int? = null,
  public val bitrate: Bitrate? = null,
  public val quality: VideoQuality? = null,
  public val videoCodec: VideoCodec = VideoCodec.Auto,
  public val audioCodec: AudioCodec = AudioCodec.Auto,
  public val frameRate: Int? = null,
  public val hdr: HdrMode = HdrMode.Auto,
  public val strict: Boolean = false,
  public val keyFrameInterval: Duration? = null,
) {
  init {
    require(heightPx == null || heightPx > 0) { "An export height has to be positive or null, got $heightPx." }
    require(frameRate == null || frameRate > 0) { "An export frame rate has to be positive or null, got $frameRate." }
    require(keyFrameInterval == null || keyFrameInterval > Duration.ZERO) {
      "A key frame interval has to be positive or null, got $keyFrameInterval."
    }
  }

  /**
   * A copy at most [heightPx] tall, or at the composition's own height when null.
   */
  public fun withHeightPx(heightPx: Int?): ExportSpec = copy(heightPx = heightPx)

  /**
   * A copy aiming for [bitrate], or letting filmstrip pick one from the quality tier when null.
   */
  public fun withBitrate(bitrate: Bitrate?): ExportSpec = copy(bitrate = bitrate)

  /**
   * A copy at a different quality tier, or the default tier when null.
   */
  public fun withQuality(quality: VideoQuality?): ExportSpec = copy(quality = quality)

  /**
   * A copy that encodes video with [videoCodec].
   */
  public fun withVideoCodec(videoCodec: VideoCodec): ExportSpec = copy(videoCodec = videoCodec)

  /**
   * A copy that encodes audio with [audioCodec].
   */
  public fun withAudioCodec(audioCodec: AudioCodec): ExportSpec = copy(audioCodec = audioCodec)

  /**
   * A copy at a different frame rate, or the source's own when null.
   */
  public fun withFrameRate(frameRate: Int?): ExportSpec = copy(frameRate = frameRate)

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
    bitrate: Bitrate? = this.bitrate,
    quality: VideoQuality? = this.quality,
    videoCodec: VideoCodec = this.videoCodec,
    audioCodec: AudioCodec = this.audioCodec,
    frameRate: Int? = this.frameRate,
    hdr: HdrMode = this.hdr,
    strict: Boolean = this.strict,
    keyFrameInterval: Duration? = this.keyFrameInterval,
  ): ExportSpec =
    ExportSpec(heightPx, bitrate, quality, videoCodec, audioCodec, frameRate, hdr, strict, keyFrameInterval)

  public companion object {
    /**
     * A preset for sharing online. It asks for at most 1080p at 4 Mbps in H.264, tone mapped to SDR. Audio codec and
     * frame rate are left to filmstrip.
     */
    public val Upload: ExportSpec =
      ExportSpec(
        heightPx = 1080,
        bitrate = Bitrate.mbps(4),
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
        bitrate = Bitrate.mbps(2),
        videoCodec = VideoCodec.H264,
        audioCodec = AudioCodec.Aac,
        hdr = HdrMode.ToneMapToSdr,
      )

    /**
     * A preset for keeping a copy at full size. It encodes HEVC with AAC audio and keeps an HDR grade, refusing an HDR
     * source on a device that cannot keep it. Height, frame rate and bitrate are left to filmstrip, which encodes at
     * [VideoQuality.High].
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
 *
 * The set is closed, so a `when` over it needs no `else`.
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
