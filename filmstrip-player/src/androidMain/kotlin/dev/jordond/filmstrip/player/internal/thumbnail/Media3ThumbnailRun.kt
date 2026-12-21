package dev.jordond.filmstrip.player.internal.thumbnail

import android.os.HandlerThread
import androidx.media3.inspector.frame.FrameExtractor
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.thumbnail.ThumbnailBatchCallback
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

internal class Media3ThumbnailRun(
  private val callback: ThumbnailBatchCallback,
) {
  @Volatile
  var isCancelled: Boolean = false
    private set

  @Volatile
  private var thread: HandlerThread? = null

  fun attach(running: HandlerThread): Boolean {
    thread = running
    if (!isCancelled) return true
    running.quitSafely()
    return false
  }

  suspend fun accepts(
    open: FrameExtractor,
    reader: CoroutineDispatcher,
  ): Boolean {
    if (!isCancelled) return true
    close(open, reader)
    return false
  }

  suspend fun close(
    open: FrameExtractor,
    reader: CoroutineDispatcher,
  ) {
    withContext(NonCancellable + reader) { open.close() }
  }

  fun deliver(
    index: Int,
    result: FrameResult,
  ) {
    if (isCancelled) {
      (result as? FrameResult.Success)?.image?.close()
      return
    }
    callback.onThumbnail(index, result)
  }

  fun failAll(
    group: List<ThumbnailRequest>,
    offset: Int,
    error: FilmstripError,
  ) {
    group.indices.forEach { deliver(offset + it, FrameResult.Failure(error)) }
  }

  fun cancel() {
    if (isCancelled) return
    isCancelled = true
  }

  fun release() {
    thread?.quitSafely()
    thread = null
  }
}
