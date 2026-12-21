package dev.jordond.filmstrip.ffmpeg.internal.preview

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegExportEngine
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.internal.process.readablePath
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads the sync samples of [source] on either side of the time [ask] names.
 *
 * The read is demux only, inside the reach [ask] hands it, and one that an earlier read of the same file already
 * covers spawns nothing.
 *
 * @return The sync samples in reach, or null when the file cannot be read or the read ran past its deadline, which a
 * caller treats as no sync sample in reach.
 */
@InternalFilmstripApi
public suspend fun FfmpegExportEngine.syncNeighbours(
  source: MediaSource,
  ask: KeyAsk,
): SyncNeighbours? {
  val path =
    try {
      withContext(Dispatchers.IO) { readablePath(source, runtime.bytesRoot) }
    } catch (_: MediaBytesFileFailure) {
      null
    } ?: return null
  val toolchain = (runtime.toolchain() as? ToolchainResult.Available)?.toolchain ?: return null
  return when (val read = runtime.syncNeighbours(toolchain, path, ask)) {
    is ProbeAnswer.Answered -> read.value
    is ProbeAnswer.Expired -> null
  }
}
