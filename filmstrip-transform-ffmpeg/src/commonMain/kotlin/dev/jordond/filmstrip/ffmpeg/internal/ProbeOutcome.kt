package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.media.MediaInfo
import kotlin.time.Duration

internal sealed interface ProbeOutcome {
  class Read(
    val info: MediaInfo,
  ) : ProbeOutcome

  class NoToolchain(
    val error: FilmstripError.ToolchainMissing,
  ) : ProbeOutcome

  data object Unreadable : ProbeOutcome

  class Undecodable(
    val layered: Boolean,
    val version: FfmpegVersion,
  ) : ProbeOutcome

  class NoDecoder(
    val info: MediaInfo,
    val codec: String,
  ) : ProbeOutcome

  class Expired(
    val operation: String,
    val deadline: Duration,
    val reason: String,
  ) : ProbeOutcome
}
