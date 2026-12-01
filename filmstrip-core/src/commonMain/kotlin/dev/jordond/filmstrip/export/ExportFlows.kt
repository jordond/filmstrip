package dev.jordond.filmstrip.export

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach

/**
 * Runs this export to the end and returns how it finished.
 *
 * Collecting the flow is what runs the export, so this suspends until it succeeds or fails. Cancelling the caller
 * cancels the export. Every [ExportStatus.Progress] is handed to [onProgress] in order on the way, and the other
 * statuses are skipped.
 *
 * @param onProgress Called with each progress update.
 * @return The [ExportStatus.Success] or [ExportStatus.Failure] the export ended on.
 * @throws NoSuchElementException when the flow completes without finishing, which no filmstrip export does.
 */
public suspend fun Flow<ExportStatus>.awaitFinished(
  onProgress: (ExportStatus.Progress) -> Unit = {},
): ExportStatus.Finished =
  onEach { if (it is ExportStatus.Progress) onProgress(it) }
    .filterIsInstance<ExportStatus.Finished>()
    .first()
