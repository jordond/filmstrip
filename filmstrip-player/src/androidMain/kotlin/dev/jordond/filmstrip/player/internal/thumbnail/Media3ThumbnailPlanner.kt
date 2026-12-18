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
import java.util.concurrent.atomic.AtomicReference

internal class Media3ThumbnailPlanner(
  components: FilmstripComponents,
  private val routes: Media3RoutePicker,
) {
  private val engine = media3ExportEngine(components, routes = routes)
  private val last = AtomicReference<Pair<Any, Media3Preview>?>(null)

  suspend fun lower(request: ThumbnailRequest): PlanResult<Media3Preview, FilmstripError> {
    val key = Triple(request.composition, request.heightPx, request.exportSpec)
    last.get()?.takeIf { (lowered, _) -> lowered == key }?.let { (_, preview) -> return PlanResult.Ready(preview) }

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
      val preview = resolved.toMedia3Preview(resolved.readClips(), routes.exportRouteOf(resolved))
      last.set(key to preview)
      PlanResult.Ready(preview)
    } catch (refused: Media3LoweringFailure) {
      PlanResult.Refused(refused.error)
    }
  }
}
