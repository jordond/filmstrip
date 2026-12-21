package dev.jordond.filmstrip.player.internal.thumbnail

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.registeredFfmpegEngine
import dev.jordond.filmstrip.player.internal.HeightLowering
import dev.jordond.filmstrip.player.internal.MISSING_FFMPEG
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.lowerAtHeight
import dev.jordond.filmstrip.still.StillEncoder
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import kotlin.time.Duration

internal open class FfmpegThumbnailPlanner(
  components: FilmstripComponents,
) {
  private val engine = components.registeredFfmpegEngine()

  open val stillEncoder: StillEncoder? get() = engine?.stillEncoder()

  suspend fun lower(request: ThumbnailRequest): PlanResult<HeightLowering, FilmstripError> =
    when (val engine = engine) {
      null -> {
        PlanResult.Refused(MISSING_FFMPEG)
      }
      else -> {
        lowerAtHeight(
          request.composition,
          request.heightPx,
          request.exportSpec,
          engine::exportGrade,
          engine::resolve,
        )
      }
    }

  open suspend fun open(
    plan: HeightLowering,
    composition: Composition,
    at: Duration,
  ): PreviewStreamResult =
    engine?.openPreview(composition, plan.spec, plan.layoutSize, at, plan.resolved.hdr)
      ?: PreviewStreamResult.Refused(MISSING_FFMPEG)
}
