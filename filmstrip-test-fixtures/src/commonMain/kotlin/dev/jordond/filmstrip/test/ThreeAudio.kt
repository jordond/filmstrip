package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.defaultAudioTrackOf
import kotlin.test.fail

public open class AudioTrackFixture(
  public val fileName: String,
  public val tracks: List<ExpectedAudioTrack>,
) {
  public fun toneOf(id: AudioTrackId): Int = tracks.single { it.id == id }.toneHz

  public fun assertProbed(
    info: MediaInfo,
    readsLanguage: Boolean = true,
  ) {
    val read = info.audioTracks.map { ExpectedAudioTrack(it.id, it.language, toneHz = 0, isDefault = it.isDefault) }
    val written = tracks.map { it.copy(toneHz = 0) }
    val compared = if (readsLanguage) read to written else read.withoutLanguage() to written.withoutLanguage()
    if (compared.first != compared.second) {
      fail("The probe read the audio tracks as $read, and the fixture carries $written.")
    }
    val default = defaultAudioTrackOf(info.audioTracks)?.id
    val flagged = (tracks.firstOrNull { it.isDefault } ?: tracks.first()).id
    if (default != flagged) fail("The probe reads track $default as the default, and the fixture flags $flagged.")
    if (info.audio?.id != flagged) fail("The probe reports track ${info.audio?.id} as its audio, not $flagged.")
  }
}

public object ThreeAudio : AudioTrackFixture(
  fileName = "three_audio.mp4",
  tracks =
    listOf(
      ExpectedAudioTrack(AudioTrackId(2), language = "eng", toneHz = 440, isDefault = false),
      ExpectedAudioTrack(AudioTrackId(3), language = "fra", toneHz = 660, isDefault = true),
      ExpectedAudioTrack(AudioTrackId(4), language = "deu", toneHz = 990, isDefault = false),
    ),
) {
  public const val FILE_NAME: String = "three_audio.mp4"
}

public object ThreeAudioGapped : AudioTrackFixture(
  fileName = "three_audio_gapped.mp4",
  tracks = ThreeAudio.tracks.zip(listOf(5L, 9L, 12L)) { track, id -> track.copy(id = AudioTrackId(id)) },
)

public object ThreeAudioMatroska : AudioTrackFixture(
  fileName = "three_audio_matroska.mkv",
  tracks = ThreeAudio.tracks.mapIndexed { ordinal, track -> track.copy(id = AudioTrackId(ordinal + 1L)) },
)

public object ThreeAudioTs : AudioTrackFixture(
  fileName = "three_audio_ts.ts",
  tracks = ThreeAudioMatroska.tracks.map { it.copy(isDefault = false) },
)

private fun List<ExpectedAudioTrack>.withoutLanguage(): List<ExpectedAudioTrack> = map { it.copy(language = null) }

public data class ExpectedAudioTrack(
  val id: AudioTrackId,
  val language: String?,
  val toneHz: Int,
  val isDefault: Boolean,
)
