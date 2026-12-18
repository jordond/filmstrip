package dev.jordond.filmstrip.player.internal.thumbnail

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media3.internal.bounds.readClips
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.preview.Media3Preview
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.exportRouteOf
import dev.jordond.filmstrip.media3.media3ExportEngine
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.lowerAtHeight
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

internal class Media3ThumbnailPlanner(
  val components: FilmstripComponents,
  private val routes: Media3RoutePicker,
  scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
) {
  private val engine = media3ExportEngine(components, routes = routes)
  private val lowerings =
    SharedLowering<Any, PlanResult<Media3Preview, FilmstripError>>(scope) { it is PlanResult.Ready }

  suspend fun lower(request: ThumbnailRequest): PlanResult<Media3Preview, FilmstripError> =
    lowerings.of(Triple(request.composition, request.heightPx, request.exportSpec)) { lowered(request) }

  private suspend fun lowered(request: ThumbnailRequest): PlanResult<Media3Preview, FilmstripError> {
    val lowering =
      when (
        val result =
          lowerAtHeight(request.composition, request.heightPx, request.exportSpec, engine::exportGrade, engine::resolve)
      ) {
        is PlanResult.Refused -> return result
        is PlanResult.Ready -> result.plan
      }

    val resolved = lowering.resolved
    return try {
      PlanResult.Ready(resolved.toMedia3Preview(resolved.readClips(), routes.exportRouteOf(resolved)))
    } catch (refused: Media3LoweringFailure) {
      PlanResult.Refused(refused.error)
    }
  }
}

internal class Media3ThumbnailPlanners(
  private val routes: Lazy<Media3RoutePicker>,
) {
  private val lock = Any()
  private var latest: Media3ThumbnailPlanner? = null

  fun of(components: FilmstripComponents): Media3ThumbnailPlanner =
    synchronized(lock) {
      latest?.takeIf { it.components === components }
        ?: Media3ThumbnailPlanner(components, routes.value).also { latest = it }
    }
}
