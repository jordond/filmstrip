package dev.jordond.filmstrip.player.internal.thumbnail

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.player.internal.HeightLowering
import dev.jordond.filmstrip.player.internal.NO_VIDEO_DECODER
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.lowerAtHeight
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.webcodecs.internal.preview.browserCanDecodeVideo
import dev.jordond.filmstrip.webcodecs.webCodecsExportEngine

internal class BrowserThumbnailPlanner(
  components: FilmstripComponents,
) {
  private val engine = webCodecsExportEngine(components)

  suspend fun lower(request: ThumbnailRequest): PlanResult<HeightLowering, FilmstripError> {
    if (!browserCanDecodeVideo()) return PlanResult.Refused(FilmstripError.DecoderRejectedInput("", NO_VIDEO_DECODER))
    return lowerAtHeight(
      request.composition,
      request.heightPx,
      request.exportSpec,
      engine::exportGrade,
      engine::resolve,
    )
  }
}
