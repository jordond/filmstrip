package dev.jordond.filmstrip.transform.internal.encode

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.export.VideoRate

/**
 * The audio bitrate an export encodes [codec] at, for the channel count of [format], or null when [codec] takes none.
 *
 * A bitrate the spec asks for is used as given. Otherwise a spec on [VideoCodec.MatchSource] takes [source], the rate
 * of the source's own audio, and anything else takes a rate per channel from its video tier times the channel count.
 * [VideoRate.Auto] and [VideoRate.Fixed] read as [DEFAULT_QUALITY]. Every answer is then held to [audioBitrateRangeOf].
 * ALAC and FLAC are lossless and take no bitrate. Neither does [AudioCodec.Auto], which only a negotiation that writes
 * no file leaves unresolved.
 *
 * The planner is the only caller, and every backend reads the answer off the plan's output format.
 */
@InternalFilmstripApi
public fun resolveAudioBitrate(
  spec: ExportSpec,
  codec: AudioCodec,
  format: AudioFormat,
  source: Bitrate?,
): Bitrate? {
  val range = audioBitrateRangeOf(codec, format.channelCount) ?: return null
  val asked =
    spec.audioBitrate
      ?: source.takeIf { spec.videoCodec == VideoCodec.MatchSource }
      ?: Bitrate(codec.perChannel(spec.tier) * format.channelCount)
  return Bitrate(asked.bitsPerSecond.coerceIn(range))
}

/**
 * The bitrates every backend's [codec] encoder takes for [channelCount] channels, or null when [codec] takes none.
 *
 * AAC and MP3 are held to 32 to 160 kbps a channel, which every encoder of them accepts. Vorbis is held to the same a
 * channel, and to at least 64 kbps in all, the lowest libvorbis writes near the rate it is asked for on one channel.
 * Opus is held to 6 to 255 kbps a channel, the range libopus documents.
 */
@InternalFilmstripApi
public fun audioBitrateRangeOf(
  codec: AudioCodec,
  channelCount: Int,
): LongRange? {
  val (low, high) =
    when (codec) {
      AudioCodec.Aac,
      AudioCodec.Mp3,
      -> AAC_MIN to AAC_MAX
      AudioCodec.Vorbis -> return maxOf(AAC_MIN * channelCount, LIBVORBIS_MIN_TOTAL)..AAC_MAX * channelCount
      AudioCodec.Opus -> OPUS_MIN to OPUS_MAX
      AudioCodec.Alac,
      AudioCodec.Flac,
      AudioCodec.None,
      AudioCodec.Auto,
      -> return null
    }
  return low * channelCount..high * channelCount
}

private val ExportSpec.tier: VideoQuality
  get() = (videoRate as? VideoRate.Quality)?.tier ?: DEFAULT_QUALITY

private fun AudioCodec.perChannel(tier: VideoQuality): Long {
  val rates = if (this == AudioCodec.Opus) OPUS_TIERS else AAC_TIERS
  return rates.getValue(tier)
}

private val AAC_TIERS =
  mapOf(
    VideoQuality.VeryLow to 32_000L,
    VideoQuality.Low to 48_000L,
    VideoQuality.Medium to 64_000L,
    VideoQuality.High to 96_000L,
    VideoQuality.VeryHigh to 128_000L,
  )

private val OPUS_TIERS =
  mapOf(
    VideoQuality.VeryLow to 16_000L,
    VideoQuality.Low to 24_000L,
    VideoQuality.Medium to 32_000L,
    VideoQuality.High to 48_000L,
    VideoQuality.VeryHigh to 64_000L,
  )

private const val AAC_MIN = 32_000L
private const val AAC_MAX = 160_000L
private const val LIBVORBIS_MIN_TOTAL = 64_000L
private const val OPUS_MIN = 6_000L
private const val OPUS_MAX = 255_000L
