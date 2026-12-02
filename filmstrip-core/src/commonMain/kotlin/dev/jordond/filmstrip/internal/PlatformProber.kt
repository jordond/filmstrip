package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult

internal expect class PlatformProber() {
  suspend fun read(source: MediaSource): SourceRead
}

internal suspend fun PlatformProber.probe(source: MediaSource): ProbeResult = read(source).toProbeResult()
