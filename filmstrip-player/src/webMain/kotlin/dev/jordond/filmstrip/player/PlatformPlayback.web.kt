package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.player.internal.BrowserPlayerEngine
import dev.jordond.filmstrip.player.internal.BrowserPreviewPlanner
import dev.jordond.filmstrip.player.internal.MonotonicPreviewClock
import dev.jordond.filmstrip.player.internal.NEAREST_KEY_READ_DEADLINE
import dev.jordond.filmstrip.player.internal.thumbnail.BrowserThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.BrowserThumbnailSource
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

internal actual fun createPlayerEngine(
  config: PlayerConfig,
  components: FilmstripComponents,
): PlayerEngine? =
  BrowserPlayerEngine(
    parent = CoroutineScope(Dispatchers.Main + SupervisorJob()),
    planner = BrowserPreviewPlanner(components, previewClock = MonotonicPreviewClock()),
    config = config,
    keyReadDeadline = NEAREST_KEY_READ_DEADLINE,
  )

internal actual fun createThumbnailSource(
  request: ThumbnailRequest,
  components: FilmstripComponents,
): ThumbnailSource? =
  BrowserThumbnailSource(
    scope = CoroutineScope(Dispatchers.Main + SupervisorJob()),
    planner = BrowserThumbnailPlanner(components),
  )
