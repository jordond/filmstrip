package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import kotlin.time.Duration

internal fun clipsOf(vararg sources: MediaSource): Sequence =
  Sequence().apply { sources.forEachIndexed { index, source -> add(ClipContent.Video(source), "clip $index") } }

internal fun Sequence.addProbed(
  source: MediaSource,
  duration: Duration,
): ClipEdit = add(ClipContent.Video(source), "clip").also { it.probed(ProbeResult.Success(audioOnly(duration))) }

private fun audioOnly(duration: Duration): MediaInfo = MediaInfo(duration, null, emptyList(), true)
