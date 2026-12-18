package dev.jordond.filmstrip.player.internal.thumbnail

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media3.internal.bounds.readClips
import dev.jordond.filmstrip.media3.internal.preview.Media3Readback
import dev.jordond.filmstrip.media3.internal.preview.Media3ReadbackPlan
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.exportRouteOf
import dev.jordond.filmstrip.media3.media3ExportEngine
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.lowerAtHeight
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal class Media3ThumbnailPlanner(
  val components: FilmstripComponents,
  private val routes: Media3RoutePicker,
  scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
) {
  private val engine = media3ExportEngine(components, routes = routes)
  private val readbacks = SerialReadbacks()
  private val lowerings =
    SharedLowering<Any, PlanResult<Media3ReadbackPlan, FilmstripError>>(
      scope,
      THUMBNAIL_LOWERING_DEADLINE,
      IDLE_LOWERINGS,
      late = { PlanResult.Refused(LOWERING_TIMED_OUT) },
      keeps = ::keepsPlan,
    )

  suspend fun <R> lowered(
    request: ThumbnailRequest,
    use: suspend (PlanResult<Media3ReadbackPlan, FilmstripError>) -> R,
  ): R =
    lowerings.using(
      Triple(request.composition, request.heightPx, request.exportSpec),
      lower = { lowerThumbnail { planOf(request) } },
      use = use,
    )

  suspend fun readbacksAt(
    plan: Media3ReadbackPlan,
    positions: List<Duration>,
    revision: Long,
  ): List<Media3Readback>? = readbacks.run { plan.readbacksAt(positions, revision) }

  private suspend fun planOf(request: ThumbnailRequest): PlanResult<Media3ReadbackPlan, FilmstripError> {
    val lowering =
      when (
        val result =
          lowerAtHeight(request.composition, request.heightPx, request.exportSpec, engine::exportGrade, engine::resolve)
      ) {
        is PlanResult.Refused -> return result
        is PlanResult.Ready -> result.plan
      }

    val resolved = lowering.resolved
    return PlanResult.Ready(Media3ReadbackPlan(resolved, resolved.readClips(), routes.exportRouteOf(resolved)))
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

internal fun keepsPlan(result: PlanResult<Media3ReadbackPlan, FilmstripError>): Boolean =
  result is PlanResult.Ready && result.plan.bounds.readsEveryWindow

internal val THUMBNAIL_LOWERING_DEADLINE: Duration = 60.seconds

private const val IDLE_LOWERINGS = 2

internal val LOWERING_TIMED_OUT: FilmstripError.TimedOut =
  FilmstripError.TimedOut(
    operation = "thumbnail lowering",
    deadline = THUMBNAIL_LOWERING_DEADLINE,
    message = "Lowering the composition for a thumbnail ran past $THUMBNAIL_LOWERING_DEADLINE, so it was stopped.",
  )
