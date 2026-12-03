package dev.jordond.filmstrip.compose.ui

import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.still.FrameRenderer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.time.Duration

@OptIn(FilmstripImplementation::class)
internal class RecordingRenderer : FrameRenderer {
  val asked: MutableList<List<Duration>> = mutableListOf()

  override suspend fun frame(
    composition: Composition,
    at: Duration,
    heightPx: Int?,
    exportSpec: ExportSpec,
  ): FrameResult = error("A strip asks for frames, never a single frame.")

  override fun frames(
    composition: Composition,
    at: List<Duration>,
    heightPx: Int?,
    exportSpec: ExportSpec,
  ): Flow<FrameResult> {
    asked += at
    return emptyFlow()
  }
}
