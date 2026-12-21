package dev.jordond.filmstrip.test

import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

/**
 * The start times and tracks ffprobe reads from a fixture a platform has to remux before it can open it.
 *
 * Every figure comes from `ffprobe -v error -of json -show_entries` with the entries
 * `stream=index,codec_type,codec_name,time_base,start_time`, `stream_disposition=default`,
 * `stream_tags=language` and `format=start_time,duration`. Each track's start is its `start_time` less the format's,
 * which is the offset a remux writes as an empty edit in front of that track.
 *
 * @property fileName The fixture's file name.
 * @property formatStart The format's `start_time`, the earliest presentation time across its tracks.
 * @property tracks The video track and then the audio tracks, in source order.
 */
public class RemuxFixture(
  public val fileName: String,
  public val formatStart: Duration,
  public val tracks: List<RemuxTrack>,
) {
  public val video: RemuxTrack get() = tracks.single { it.isVideo }

  public val audio: List<RemuxTrack> get() = tracks.filterNot { it.isVideo }
}

/**
 * A track of a [RemuxFixture].
 *
 * @property codec The codec name ffprobe reports.
 * @property isVideo Whether this is the video track.
 * @property start The track's `start_time` in the source, before the format's start is taken off.
 * @property language The language tag, null when the container writes none.
 * @property isDefault Whether the container flags the track as the default.
 */
public data class RemuxTrack(
  val codec: String,
  val isVideo: Boolean,
  val start: Duration,
  val language: String? = null,
  val isDefault: Boolean = false,
)

public object RemuxFixtures {
  public val HevcOpusMatroska: RemuxFixture =
    RemuxFixture(
      "hevc_opus_matroska.mkv",
      Duration.ZERO,
      listOf(RemuxTrack("hevc", true, Duration.ZERO), RemuxTrack("opus", false, Duration.ZERO)),
    )

  public val H264FlacMatroska: RemuxFixture =
    RemuxFixture(
      "h264_flac_matroska.mkv",
      Duration.ZERO,
      listOf(RemuxTrack("h264", true, Duration.ZERO), RemuxTrack("flac", false, Duration.ZERO)),
    )

  public val Vp9OpusWebm: RemuxFixture =
    RemuxFixture(
      "vp9_opus_webm.webm",
      Duration.ZERO,
      listOf(RemuxTrack("vp9", true, Duration.ZERO), RemuxTrack("opus", false, Duration.ZERO)),
    )

  public val NtscBframesTs: RemuxFixture =
    RemuxFixture(
      "ntsc_bframes_ts.ts",
      1_445_400.microsecondsAsDuration(),
      listOf(
        RemuxTrack("h264", true, 1_466_733.microsecondsAsDuration()),
        RemuxTrack("aac", false, 1_445_400.microsecondsAsDuration()),
      ),
    )

  public val ThreeAudioMatroska: RemuxFixture =
    RemuxFixture(
      "three_audio_matroska.mkv",
      Duration.ZERO,
      listOf(
        RemuxTrack("h264", true, Duration.ZERO),
        RemuxTrack("aac", false, Duration.ZERO, "eng"),
        RemuxTrack("aac", false, Duration.ZERO, "fra", isDefault = true),
        RemuxTrack("aac", false, Duration.ZERO, "deu"),
      ),
    )

  public val VorbisAacMatroska: RemuxFixture =
    RemuxFixture(
      "vorbis_aac_matroska.mkv",
      Duration.ZERO,
      listOf(
        RemuxTrack("h264", true, 3_000.microseconds),
        RemuxTrack("vorbis", false, Duration.ZERO, "eng"),
        RemuxTrack("aac", false, 3_000.microseconds, "fra", isDefault = true),
      ),
    )

  public val AudioCodecsMatroska: RemuxFixture =
    RemuxFixture(
      "audio_codecs_matroska.mkv",
      Duration.ZERO,
      listOf(
        RemuxTrack("h264", true, Duration.ZERO),
        RemuxTrack("pcm_s16le", false, Duration.ZERO, "eng"),
        RemuxTrack("pcm_f32le", false, Duration.ZERO, "fra"),
        RemuxTrack("mp3", false, Duration.ZERO, "deu"),
        RemuxTrack("ac3", false, Duration.ZERO, "spa"),
        RemuxTrack("eac3", false, Duration.ZERO, "ita"),
      ),
    )

  public val Pcm96kMatroska: RemuxFixture =
    RemuxFixture(
      "pcm_96k_matroska.mkv",
      Duration.ZERO,
      listOf(
        RemuxTrack("h264", true, Duration.ZERO),
        RemuxTrack("pcm_s16le", false, Duration.ZERO, "eng"),
        RemuxTrack("pcm_f32le", false, Duration.ZERO, "fra"),
      ),
    )

  public val Mpeg4AacMatroska: RemuxFixture =
    RemuxFixture(
      "mpeg4_aac_matroska.mkv",
      Duration.ZERO,
      listOf(RemuxTrack("mpeg4", true, Duration.ZERO), RemuxTrack("aac", false, Duration.ZERO)),
    )

  public val Av1OpusMatroska: RemuxFixture =
    RemuxFixture(
      "av1_opus_matroska.mkv",
      Duration.ZERO,
      listOf(RemuxTrack("av1", true, Duration.ZERO), RemuxTrack("opus", false, Duration.ZERO)),
    )

  public val RotatedMatroska: RemuxFixture =
    RemuxFixture(
      "rotated_matroska.mkv",
      Duration.ZERO,
      listOf(RemuxTrack("h264", true, Duration.ZERO), RemuxTrack("aac", false, Duration.ZERO)),
    )

  public val ThreeAudioTs: RemuxFixture =
    RemuxFixture(
      "three_audio_ts.ts",
      1_445_333.microsecondsAsDuration(),
      listOf(
        RemuxTrack("h264", true, 1_466_667.microsecondsAsDuration()),
        RemuxTrack("aac", false, 1_445_333.microsecondsAsDuration()),
        RemuxTrack("aac", false, 1_445_333.microsecondsAsDuration()),
        RemuxTrack("aac", false, 1_445_333.microsecondsAsDuration()),
      ),
    )
}

private fun Int.microsecondsAsDuration(): Duration = this.microseconds
