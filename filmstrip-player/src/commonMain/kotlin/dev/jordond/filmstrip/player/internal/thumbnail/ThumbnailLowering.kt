package dev.jordond.filmstrip.player.internal.thumbnail

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.PlannedPlayerEngine
import kotlin.coroutines.cancellation.CancellationException

internal suspend inline fun <P> lowerThumbnail(
  lower: () -> PlanResult<P, FilmstripError>,
): PlanResult<P, FilmstripError> =
  try {
    lower()
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (
    @Suppress("TooGenericExceptionCaught") broken: Exception,
  ) {
    PlanResult.Refused(
      FilmstripError.Underlying(
        null,
        broken.failureDetail(),
      ),
    )
  }
