package dev.jordond.filmstrip.internal

import android.media.MediaFormat
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.TrackHeader
import dev.jordond.filmstrip.media.audioLanguageOf
import dev.jordond.filmstrip.media.audioTrackIdOf
import dev.jordond.filmstrip.media.trackCodecOf
import kotlin.time.Duration

internal fun audioTracksOf(
  formats: List<MediaFormat>,
  headers: MovieHeaders,
): List<AudioTrackInfo> {
  if (formats.isEmpty()) {
    return listOf(
      AudioTrackInfo(audioTrackIdOf(isMovie = false, null, 0), trackCodecOf(""), 0, 0, null, null, isDefault = false),
    )
  }
  val isMovie = headers.tracks != null
  val sound = headers.tracks?.filter { it.isSound }.orEmpty()
  return formats.mapIndexed { ordinal, format ->
    val formatId = format.int(MediaFormat.KEY_TRACK_ID)?.toLong()
    val header = if (formatId == null) sound.getOrNull(ordinal) else sound.firstOrNull { it.id == formatId }
    AudioTrackInfo(
      id = audioTrackIdOf(isMovie, header?.id, ordinal),
      codec = trackCodecOf(format.string(MediaFormat.KEY_MIME).orEmpty()),
      sampleRate = format.int(MediaFormat.KEY_SAMPLE_RATE) ?: 0,
      channelCount = format.int(MediaFormat.KEY_CHANNEL_COUNT) ?: 0,
      bitrate = format.int(MediaFormat.KEY_BIT_RATE)?.toLong()?.let(::Bitrate),
      language = audioLanguageOf(header?.language ?: format.string(MediaFormat.KEY_LANGUAGE)),
      isDefault = header?.isEnabled ?: false,
    )
  }
}

internal class MovieHeaders(
  val duration: Duration?,
  val tracks: List<TrackHeader>?,
  val overrun: Long? = null,
  val alpha: CodecKind? = null,
) {
  companion object {
    val None = MovieHeaders(null, null)
  }
}

private fun MediaFormat.int(key: String): Int? = if (containsKey(key)) getInteger(key) else null

private fun MediaFormat.string(key: String): String? = if (containsKey(key)) getString(key) else null
