package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.ffmpeg.internal.lowering.DecodedFrame
import dev.jordond.filmstrip.ffmpeg.internal.lowering.SdColor
import dev.jordond.filmstrip.ffmpeg.internal.probe.SourceStart
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.media.MediaSource

internal sealed interface SourceColorRead {
  class Read(
    val sdColors: Map<MediaSource, SdColor>,
    val bt709Sources: Set<MediaSource>,
    val untaggedSources: Set<MediaSource>,
    val tailFormatSources: Set<MediaSource>,
    val decodes: Map<MediaSource, DecodedFrame>,
    val starts: Map<MediaSource, SourceStart>,
  ) : SourceColorRead

  class Refused(
    val error: FilmstripError,
  ) : SourceColorRead
}

internal suspend fun FfmpegRuntime.sourceColorsOf(
  toolchain: Toolchain,
  composition: Composition,
  pathOf: suspend (MediaSource) -> String?,
): SourceColorRead {
  val reads = mutableMapOf<MediaSource, FfmpegRuntime.ColorRead>()
  val starts = mutableMapOf<MediaSource, SourceStart>()
  val sources =
    composition.tracks
      .filter { it.content != TrackContent.Audio }
      .flatMap { it.clips }
      .map { it.source }
      .distinct()
  for (source in sources) {
    val path = pathOf(source) ?: continue
    when (val read = colorRead(toolchain, path)) {
      is ProbeAnswer.Expired -> {
        return SourceColorRead.Refused(read.timedOut())
      }
      is ProbeAnswer.Answered -> {
        read.value?.let { reads[source] = it }
      }
    }
    if (source !in reads) continue
    when (val start = sourceStart(toolchain, path)) {
      is ProbeAnswer.Expired -> {
        return SourceColorRead.Refused(start.timedOut())
      }
      is ProbeAnswer.Answered -> {
        start.value?.let { starts[source] = it }
      }
    }
  }
  return SourceColorRead.Read(
    sdColors = reads.mapNotNull { (source, read) -> read.sdColor?.let { source to it } }.toMap(),
    bt709Sources = reads.filterValues { it.isTaggedBt709 }.keys,
    untaggedSources = reads.filterValues { it.isUntagged }.keys,
    tailFormatSources = reads.filterValues { it.decodesToTailFormat }.keys,
    decodes = reads.mapValues { it.value.frame },
    starts = starts,
  )
}
