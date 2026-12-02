package dev.jordond.filmstrip.sample

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.media.FrameRate
import kotlin.time.Duration.Companion.seconds

@Stable
public class ExportOptions {
  public var targetHeight: Int? by mutableStateOf(DEFAULT_HEIGHT)
  public var videoCodec: VideoCodec by mutableStateOf(VideoCodec.Auto)
  public var audioCodec: AudioCodec by mutableStateOf(AudioCodec.Auto)
  public var frameRate: FrameRate? by mutableStateOf(null)
  public var hdr: HdrMode by mutableStateOf(HdrMode.Auto)
  public var strict: Boolean by mutableStateOf(false)
  public var keyFrameSeconds: Int? by mutableStateOf(null)

  private var bitrateState: Int? by mutableStateOf(DEFAULT_MBPS)
  private var qualityState: VideoQuality? by mutableStateOf(null)

  public var bitrateMbps: Int?
    get() = bitrateState
    set(value) {
      bitrateState = value
      if (value != null) qualityState = null
    }

  public var quality: VideoQuality?
    get() = qualityState
    set(value) {
      qualityState = value
      if (value != null) bitrateState = null
    }

  public fun spec(): ExportSpec =
    ExportSpec(
      heightPx = targetHeight,
      videoRate = videoRate(),
      videoCodec = videoCodec,
      audioCodec = audioCodec,
      frameRate = frameRate,
      hdr = hdr,
      strict = strict,
      keyFrameInterval = keyFrameSeconds?.seconds,
    )

  public fun apply(preset: ExportSpec) {
    targetHeight = preset.heightPx
    videoCodec = preset.videoCodec
    audioCodec = preset.audioCodec
    frameRate = preset.frameRate
    hdr = preset.hdr
    strict = preset.strict
    keyFrameSeconds = preset.keyFrameInterval?.inWholeSeconds?.toInt()
    val rate = preset.videoRate
    bitrateState = (rate as? VideoRate.Fixed)?.let { (it.bitrate.bitsPerSecond / BITS_PER_MBPS).toInt() }
    qualityState = (rate as? VideoRate.Quality)?.tier
  }

  private fun videoRate(): VideoRate {
    val mbps = bitrateMbps
    val tier = quality
    return when {
      mbps != null -> VideoRate.Fixed(Bitrate.mbps(mbps))
      tier != null -> VideoRate.Quality(tier)
      else -> VideoRate.Auto
    }
  }

  public companion object {
    private const val DEFAULT_HEIGHT = 1080
    private const val DEFAULT_MBPS = 4
    private const val BITS_PER_MBPS = 1_000_000L

    public val Presets: List<Pair<String, ExportSpec>> =
      listOf(
        "Upload" to ExportSpec.Upload,
        "Share" to ExportSpec.Share,
        "Archive" to ExportSpec.Archive,
        "Original" to ExportSpec.Original,
      )
  }
}
