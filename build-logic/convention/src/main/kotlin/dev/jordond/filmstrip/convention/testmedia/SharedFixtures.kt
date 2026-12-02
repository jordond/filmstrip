package dev.jordond.filmstrip.convention.testmedia

/**
 * The fixtures several modules publish, written once here so every module rolls the same clip.
 */
object SharedFixtures {
  /**
   * Three audio tracks at three tones with the middle one flagged as the default, so a test can hear which track a
   * clip played and tell the default rule apart from taking the first track.
   */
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

  /**
   * [ThreeAudio] with track ids that skip, the video on 1 and the audio on 5, 9 and 12, so a test can tell a prober
   * that reads the id in a track header from one that counts the tracks.
   */
  val ThreeAudioGapped: FixtureSpec =
    ThreeAudio.copy(
      name = "three_audio_gapped",
      videoTrackId = 1,
      audioTracks = ThreeAudio.audioTracks.zip(listOf(5, 9, 12)) { track, id -> track.copy(trackId = id) },
    )

  /**
   * [ThreeAudio] written as Matroska, so a test can check what a prober reads off a container with no MP4 track
   * headers, the default flag above all.
   */
  val ThreeAudioMatroska: FixtureSpec =
    ThreeAudio.copy(name = "three_audio_matroska", container = FixtureContainer.Matroska)

  /**
   * [ThreeAudio] written as an MPEG transport stream, so a test can check that a container numbering its streams by
   * packet id names its tracks by their place. A transport stream carries no default flag, so none is flagged.
   */
  val ThreeAudioTs: FixtureSpec =
    ThreeAudio.copy(
      name = "three_audio_ts",
      container = FixtureContainer.MpegTs,
      audioTracks = ThreeAudio.audioTracks.map { it.copy(isDefault = false) },
    )

  /**
   * A wide clip, 160x90 at hue 0. With [JoinTall] and [JoinSquare] it gives a join test three sizes whose cut to one
   * aspect lands at different offsets in the output frame.
   */
  val JoinWide: FixtureSpec = FixtureSpec("join_wide", 160, 90, 30, 1.0, 48000, 2, bitrateKbps = 300)

  /**
   * A tall clip, 90x160 at hue 120, for the same join tests as [JoinWide].
   */
  val JoinTall: FixtureSpec = FixtureSpec("join_tall", 90, 160, 30, 1.0, 48000, 2, bitrateKbps = 300, hue = 120)

  /**
   * A square clip, 120x120 at hue 240, for the same join tests as [JoinWide].
   */
  val JoinSquare: FixtureSpec = FixtureSpec("join_square", 120, 120, 30, 1.0, 48000, 2, bitrateKbps = 300, hue = 240)

  /**
   * A ten-bit HEVC clip tagged `hvc1` with a PQ transfer and the graded patch, 1280x720 for two seconds, for a test
   * that needs a real HEVC file rather than one its own platform encoded.
   */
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

  /**
   * Two seconds of H.264 with AAC at 30000/1001, the NTSC rate a phone or a camcorder records at, so a test can check
   * that a prober reports the ratio and that an export at the source's own rate repeats no frame.
   */
  val Ntsc: FixtureSpec =
    FixtureSpec("ntsc_2997", 320, 240, 30000, 2.0, 48000, 2, bitrateKbps = 500, frameRateDenominator = 1001)
}
