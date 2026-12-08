package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.MissingContextPlayerEngine
import dev.jordond.filmstrip.player.internal.MissingContextThumbnailSource
import dev.jordond.filmstrip.player.internal.MonotonicPreviewClock
import dev.jordond.filmstrip.player.internal.NEAREST_KEY_READ_DEADLINE
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailSource
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

internal actual fun createPlayerEngine(
  config: PlayerConfig,
  components: FilmstripComponents,
): PlayerEngine? = media3PlayerEngine(config, components, Media3RoutePicker.Device)

internal fun media3PlayerEngine(
  config: PlayerConfig,
  components: FilmstripComponents,
  routes: Media3RoutePicker,
): PlayerEngine {
  val parent = CoroutineScope(Dispatchers.Main + SupervisorJob())
  val context = FilmstripContext.get() ?: return MissingContextPlayerEngine(parent)
  return Media3PlayerEngine(
    parent = parent,
    context = context,
    planner = Media3PreviewPlanner(components, MonotonicPreviewClock(), routes = routes),
    config = config,
    keyReadDeadline = NEAREST_KEY_READ_DEADLINE,
  )
}

internal actual fun createThumbnailSource(
  request: ThumbnailRequest,
  components: FilmstripComponents,
): ThumbnailSource? {
  val context = FilmstripContext.get() ?: return MissingContextThumbnailSource
  return Media3ThumbnailSource(
    scope = CoroutineScope(Dispatchers.Main + SupervisorJob()),
    context = context,
    planner = Media3ThumbnailPlanner(components, Media3RoutePicker.Device),
  )
}
