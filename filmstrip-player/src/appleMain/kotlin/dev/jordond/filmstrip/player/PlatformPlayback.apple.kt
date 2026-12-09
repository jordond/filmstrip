package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.AvPreviewPlanner
import dev.jordond.filmstrip.player.internal.MonotonicPreviewClock
import dev.jordond.filmstrip.player.internal.NEAREST_KEY_READ_DEADLINE
import dev.jordond.filmstrip.player.internal.thumbnail.AvThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.AvThumbnailSource
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

private fun playerEngine(
  config: PlayerConfig,
  components: FilmstripComponents,
): PlayerEngine =
  AvPlayerEngine(
    parent = CoroutineScope(Dispatchers.Main + SupervisorJob()),
    planner = AvPreviewPlanner(components, MonotonicPreviewClock()),
    config = config,
    keyReadDeadline = NEAREST_KEY_READ_DEADLINE,
  )

private fun thumbnailSource(components: FilmstripComponents): ThumbnailSource =
  AvThumbnailSource(
    scope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
    planner = AvThumbnailPlanner(components),
  )

internal actual fun platformPlayback(builder: FilmstripBuilder): PlatformPlayback =
  PlatformPlayback(
    createPlayerEngine = ::playerEngine,
    createThumbnailSource = { _, components -> thumbnailSource(components) },
  )
