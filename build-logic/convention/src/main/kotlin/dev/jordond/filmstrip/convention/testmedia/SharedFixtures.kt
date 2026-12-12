package dev.jordond.filmstrip.convention.testmedia

object SharedFixtures {
  val ThreeAudio: FixtureSpec =
    FixtureSpec(
      "three_audio",
      320,
      240,
      30,
      2.0,
      48000,
      2,
      bitrateKbps = 500,
      audioTracks =
        listOf(
          AudioTrackSpec(toneHz = 440, language = "eng"),
          AudioTrackSpec(toneHz = 660, language = "fra", isDefault = true),
          AudioTrackSpec(toneHz = 990, language = "deu"),
        ),
    )

  val ThreeAudioGapped: FixtureSpec =
    ThreeAudio.copy(
      name = "three_audio_gapped",
      videoTrackId = 1,
      audioTracks = ThreeAudio.audioTracks.zip(listOf(5, 9, 12)) { track, id -> track.copy(trackId = id) },
    )

  val SurroundMatroska: FixtureSpec =
    FixtureSpec(
      "surround_51_matroska",
      320,
      240,
      30,
      2.0,
      44100,
      6,
      bitrateKbps = 300,
      container = FixtureContainer.Matroska,
    )

  val ThreeAudioMatroska: FixtureSpec =
    ThreeAudio.copy(name = "three_audio_matroska", container = FixtureContainer.Matroska)

  val ThreeAudioTs: FixtureSpec =
    ThreeAudio.copy(
      name = "three_audio_ts",
      container = FixtureContainer.MpegTs,
      audioTracks = ThreeAudio.audioTracks.map { it.copy(isDefault = false) },
    )

  val JoinWide: FixtureSpec = FixtureSpec("join_wide", 160, 90, 30, 1.0, 48000, 2, bitrateKbps = 300)

  val JoinTall: FixtureSpec = FixtureSpec("join_tall", 90, 160, 30, 1.0, 48000, 2, bitrateKbps = 300, hue = 120)

  val JoinSquare: FixtureSpec = FixtureSpec("join_square", 120, 120, 30, 1.0, 48000, 2, bitrateKbps = 300, hue = 240)

  val ExportHdr: FixtureSpec =
    FixtureSpec(
      "export_hdr",
      1280,
      720,
      30,
      2.0,
      48000,
      2,
      bitrateKbps = 6_000,
      transfer = FixtureTransfer.Pq,
      patch = FixturePatch.Graded,
    )

  val Ntsc: FixtureSpec =
    FixtureSpec("ntsc_2997", 320, 240, 30000, 2.0, 48000, 2, bitrateKbps = 500, frameRateDenominator = 1001)

  val HevcOpusMatroska: FixtureSpec =
    FixtureSpec(
      "hevc_opus_matroska",
      320,
      240,
      30,
      2.0,
      48000,
      2,
      bitrateKbps = 500,
      audioTracks = listOf(AudioTrackSpec(codec = FixtureAudioCodec.Opus)),
      container = FixtureContainer.Matroska,
      videoCodec = FixtureVideoCodec.Hevc,
    )

  val H264FlacMatroska: FixtureSpec =
    HevcOpusMatroska.copy(
      name = "h264_flac_matroska",
      audioTracks = listOf(AudioTrackSpec(codec = FixtureAudioCodec.Flac)),
      videoCodec = FixtureVideoCodec.H264,
    )

  val Vp9OpusWebm: FixtureSpec =
    HevcOpusMatroska.copy(
      name = "vp9_opus_webm",
      container = FixtureContainer.WebM,
      videoCodec = FixtureVideoCodec.Vp9,
    )

  val Vp9Aac: FixtureSpec =
    HevcOpusMatroska.copy(
      name = "vp9_aac",
      audioTracks = listOf(AudioTrackSpec()),
      container = FixtureContainer.Mp4,
      videoCodec = FixtureVideoCodec.Vp9,
    )

  val NtscBframesTs: FixtureSpec =
    Ntsc.copy(name = "ntsc_bframes_ts", container = FixtureContainer.MpegTs)

  val VorbisAacMatroska: FixtureSpec =
    ThreeAudio.copy(
      name = "vorbis_aac_matroska",
      container = FixtureContainer.Matroska,
      audioTracks =
        listOf(
          AudioTrackSpec(toneHz = 440, language = "eng", codec = FixtureAudioCodec.Vorbis),
          AudioTrackSpec(toneHz = 660, language = "fra", isDefault = true),
        ),
    )

  val AudioCodecsMatroska: FixtureSpec =
    HevcOpusMatroska.copy(
      name = "audio_codecs_matroska",
      videoCodec = FixtureVideoCodec.H264,
      audioTracks =
        listOf(
          AudioTrackSpec(toneHz = 440, language = "eng", codec = FixtureAudioCodec.PcmS16),
          AudioTrackSpec(toneHz = 550, language = "fra", codec = FixtureAudioCodec.PcmF32),
          AudioTrackSpec(toneHz = 660, language = "deu", codec = FixtureAudioCodec.Mp3),
          AudioTrackSpec(toneHz = 770, language = "spa", codec = FixtureAudioCodec.Ac3),
          AudioTrackSpec(toneHz = 880, language = "ita", codec = FixtureAudioCodec.Eac3),
        ),
    )

  val Pcm96kMatroska: FixtureSpec =
    HevcOpusMatroska.copy(
      name = "pcm_96k_matroska",
      durationSeconds = 1.0,
      sampleRate = 96000,
      videoCodec = FixtureVideoCodec.H264,
      audioTracks =
        listOf(
          AudioTrackSpec(toneHz = 440, language = "eng", codec = FixtureAudioCodec.PcmS16),
          AudioTrackSpec(toneHz = 550, language = "fra", codec = FixtureAudioCodec.PcmF32),
        ),
    )

  val Mpeg4AacMatroska: FixtureSpec =
    HevcOpusMatroska.copy(
      name = "mpeg4_aac_matroska",
      videoCodec = FixtureVideoCodec.Mpeg4,
      audioTracks = listOf(AudioTrackSpec()),
    )

  val Av1OpusMatroska: FixtureSpec =
    HevcOpusMatroska.copy(name = "av1_opus_matroska", videoCodec = FixtureVideoCodec.Av1)

  val RotatedMatroska: FixtureSpec =
    HevcOpusMatroska.copy(
      name = "rotated_matroska",
      videoCodec = FixtureVideoCodec.H264,
      audioTracks = listOf(AudioTrackSpec()),
      rotationDegrees = 90,
    )

  val RotatedMp4: FixtureSpec =
    RotatedMatroska.copy(name = "rotated_mp4", container = FixtureContainer.Mp4)
}
