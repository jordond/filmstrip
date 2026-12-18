package dev.jordond.filmstrip.player

import androidx.media3.transformer.CompositionPlayer
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.media3Routes
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.MissingContextPlayerEngine
import dev.jordond.filmstrip.player.internal.MissingContextThumbnailSource
import dev.jordond.filmstrip.player.internal.MonotonicPreviewClock
import dev.jordond.filmstrip.player.internal.NEAREST_KEY_READ_DEADLINE
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanners
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailSource
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

internal class Media3Playback(
  val routes: Lazy<Media3RoutePicker>,
  planners: Media3ThumbnailPlanners = Media3ThumbnailPlanners(routes),
) : PlatformPlayback(
    createPlayerEngine = { config, components -> media3PlayerEngine(config, components, routes.value) },
    createThumbnailSource = { _, components -> media3ThumbnailSource(components, planners) },
  )

internal actual fun platformPlayback(builder: FilmstripBuilder): PlatformPlayback =
  Media3Playback(builder.media3Routes())

internal fun media3PlayerEngine(
  config: PlayerConfig,
  components: FilmstripComponents,
  routes: Media3RoutePicker,
  tunePlayer: CompositionPlayer.Builder.() -> Unit = {},
): PlayerEngine {
  val parent = CoroutineScope(Dispatchers.Main + SupervisorJob())
  val context = FilmstripContext.get() ?: return MissingContextPlayerEngine(parent)
  return Media3PlayerEngine(
    parent = parent,
    context = context,
    planner = Media3PreviewPlanner(components, MonotonicPreviewClock(), routes = routes),
    config = config,
    keyReadDeadline = NEAREST_KEY_READ_DEADLINE,
    tunePlayer = tunePlayer,
  )
}

internal fun media3ThumbnailSource(
  components: FilmstripComponents,
  planners: Media3ThumbnailPlanners,
): ThumbnailSource {
  val context = FilmstripContext.get() ?: return MissingContextThumbnailSource
  return Media3ThumbnailSource(
    scope = CoroutineScope(Dispatchers.Main + SupervisorJob()),
    context = context,
    planner = planners.of(components),
  )
}
