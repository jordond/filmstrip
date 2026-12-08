package dev.jordond.filmstrip.player.internal.thumbnail

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.avFoundationExportEngine
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.builtOnIo
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.lowerAtHeight
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

internal class AvThumbnailPlanner(
  components: FilmstripComponents,
  private val bytesRoot: String = AppleScratch.defaultRoot,
) {
  private val engine = avFoundationExportEngine(components)

  suspend fun lower(request: ThumbnailRequest): PlanResult<AvComposition, FilmstripError> {
    val lowering =
      when (
        val result =
          lowerAtHeight(request.composition, request.heightPx, request.exportSpec, engine::exportGrade, engine::resolve)
      ) {
        is PlanResult.Refused -> return result
        is PlanResult.Ready -> result.plan
      }

    return try {
      PlanResult.Ready(builtOnIo { lowering.resolved.toAvComposition(bytesRoot) })
    } catch (refused: AvLoweringFailure) {
      PlanResult.Refused(refused.error)
    } catch (failure: MediaBytesFileFailure) {
      PlanResult.Refused(FilmstripError.SourceUnreadable(failure.source, failure.message))
    }
  }
}
