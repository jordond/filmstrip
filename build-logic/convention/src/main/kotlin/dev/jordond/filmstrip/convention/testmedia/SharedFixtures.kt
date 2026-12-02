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
}
