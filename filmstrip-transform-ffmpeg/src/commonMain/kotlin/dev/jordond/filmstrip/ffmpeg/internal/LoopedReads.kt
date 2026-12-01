package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LoopedAsk
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LoopedSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.isListable
import dev.jordond.filmstrip.ffmpeg.internal.lowering.listablePath
import dev.jordond.filmstrip.ffmpeg.internal.lowering.loopedReadOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.relInOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.soundRelInOf
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassStream
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe

/**
 * The lists every looping clip of a plan reads its picture and sound off, or why one of them could not be proven.
 */
internal sealed interface LoopedReads {
  /**
   * @property bySourceIndex Each looping clip's read, by its source index on the primary track.
   */
  class Read(
    val bySourceIndex: Map<Int, LoopedSource>,
  ) : LoopedReads

  class Refused(
    val error: FilmstripError,
  ) : LoopedReads
}

/**
 * Proves what each of [asks] reads through [FfmpegRuntime.sourceStart] and [FfmpegRuntime.passRead].
 *
 * The picture's source time counts from the start of an input reading the clip's picture and its sound, which is where
 * a clip laid once counts from. The sound's counts from there too, and is proven over the sound's own packets for a
 * list of its own. A source [pathOf] finds no path for is left out, since the lowering refuses it before its read is
 * looked at. A source whose starts cannot be read, or whose path holds a line break a list cannot name,
 * refuses the edit as [FilmstripError.SourceUnreadable], and a read stopped at its deadline as
 * [FilmstripError.TimedOut].
 *
 * @param pathOf The path ffprobe reads a source from, or null when it has none.
 */
internal suspend fun FfmpegRuntime.loopedReadsOf(
  toolchain: Toolchain,
  asks: List<LoopedAsk>,
  pathOf: suspend (MediaSource) -> String?,
): LoopedReads {
  val reads = mutableMapOf<Int, LoopedSource>()
  for (ask in asks) {
    val path = pathOf(ask.source) ?: continue
    if (!isListable(listablePath(path))) {
      return LoopedReads.Refused(FilmstripError.SourceUnreadable(ask.source.describe(), UNLISTABLE_PATH))
    }
    val start =
      when (val answer = sourceStart(toolchain, path)) {
        is ProbeAnswer.Expired -> return LoopedReads.Refused(answer.timedOut())
        is ProbeAnswer.Answered -> answer.value
      } ?: return LoopedReads.Refused(FilmstripError.SourceUnreadable(ask.source.describe(), NO_SOURCE_START))
    val effectiveStart = start.effectiveStart(readsVideo = true, ask.audioOrdinal)
    val pass =
      when (
        val answer =
          passRead(
            toolchain,
            path,
            start,
            effectiveStart,
            relInOf(ask.opening),
            ask.opening,
            ask.end,
            PassStream.Picture,
          )
      ) {
        is ProbeAnswer.Expired -> return LoopedReads.Refused(answer.timedOut())
        is ProbeAnswer.Answered -> answer.value
      }
    val sound =
      ask.sound?.let { sound ->
        val audio =
          start.audio.getOrNull(sound.ordinal)
            ?: return LoopedReads.Refused(FilmstripError.SourceUnreadable(ask.source.describe(), NO_SOURCE_START))
        val stream = PassStream.Sound(audio.index)
        val relIn = soundRelInOf(audio, sound.opening)
        when (val answer = passRead(toolchain, path, start, effectiveStart, relIn, sound.opening, sound.end, stream)) {
          is ProbeAnswer.Expired -> {
            return LoopedReads.Refused(answer.timedOut())
          }
          is ProbeAnswer.Answered -> {
            loopedReadOf(
              listablePath(path),
              sound.readsSound,
              ask.sourceLength,
              answer.value,
              stream,
            )
          }
        }
      }
    reads[ask.sourceIndex] =
      LoopedSource(
        read = loopedReadOf(listablePath(path), ask.laysPicture, ask.sourceLength, pass),
        sound = sound,
      )
  }
  return LoopedReads.Read(reads)
}

private const val NO_SOURCE_START = "ffprobe could not read where the file's timestamps begin."

/**
 * Why a looping clip whose file has a line break in its path is refused.
 */
internal const val UNLISTABLE_PATH: String =
  "A looping clip's picture is read off an ffmpeg concat list, which cannot name a path holding a line break."
