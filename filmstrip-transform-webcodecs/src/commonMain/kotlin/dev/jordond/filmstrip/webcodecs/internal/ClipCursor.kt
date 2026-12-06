@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import kotlin.js.ExperimentalWasmJsInterop

internal class ClipCursor private constructor(
  val clip: RenderedClip,
  private val stream: FrameStream?,
  private var ahead: VideoSample?,
) {
  private var current: VideoSample? = null
  private var closed = false

  suspend fun sampleAt(sourceUs: Double): VideoSample? {
    while (true) {
      val next = ahead
      if (next == null || next.microsecondTimestamp > sourceUs) break
      current?.close()
      current = next
      ahead = stream?.next()
    }
    return nearerOf(current, ahead, sourceUs)
  }

  fun close() {
    if (closed) return
    closed = true
    current?.close()
    ahead?.close()
    stream?.close()
  }

  companion object {
    suspend fun open(
      clip: RenderedClip,
      framesOf: suspend (RenderedClip) -> FrameStream?,
    ): ClipCursor {
      val solid = clip.source as? MediaSource.Solid
      if (solid != null) return ClipCursor(clip, null, solidSample(solid))
      val stream = framesOf(clip) ?: throw BrowserExportFailure(unreadableMessage(clip.source))
      val first =
        try {
          stream.next()
        } catch (failure: Throwable) {
          stream.close()
          throw failure
        }
      return ClipCursor(clip, stream, first)
    }
  }
}
