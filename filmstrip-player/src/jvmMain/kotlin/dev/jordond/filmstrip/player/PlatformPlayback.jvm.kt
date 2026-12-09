package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.player.internal.AudioOutput
import dev.jordond.filmstrip.player.internal.FfmpegPlayerEngine
import dev.jordond.filmstrip.player.internal.FfmpegPreviewPlanner
import dev.jordond.filmstrip.player.internal.javaSoundProbe
import dev.jordond.filmstrip.player.internal.openJavaSoundSink
import dev.jordond.filmstrip.player.internal.thumbnail.FfmpegThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.FfmpegThumbnailSource
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob

@OptIn(ExperimentalCoroutinesApi::class)
private fun playerEngine(
  config: PlayerConfig,
  components: FilmstripComponents,
): PlayerEngine =
  FfmpegPlayerEngine(
    parent = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + SupervisorJob()),
    planner = FfmpegPreviewPlanner(components),
    config = config,
    audio = AudioOutput(opens = javaSoundProbe::opens, open = ::openJavaSoundSink),
  )

private fun thumbnailSource(components: FilmstripComponents): ThumbnailSource =
  FfmpegThumbnailSource(
    scope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + SupervisorJob()),
    planner = FfmpegThumbnailPlanner(components),
  )

internal actual fun platformPlayback(builder: FilmstripBuilder): PlatformPlayback =
  PlatformPlayback(
    createPlayerEngine = ::playerEngine,
    createThumbnailSource = { _, components -> thumbnailSource(components) },
  )
