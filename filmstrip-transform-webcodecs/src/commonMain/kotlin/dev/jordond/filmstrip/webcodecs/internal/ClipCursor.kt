@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.render.LayerSide
import kotlin.js.ExperimentalWasmJsInterop

internal class ClipCursor private constructor(
  val clip: RenderedClip,
  val origin: RenderedClip,
  private val stream: FrameStream?,
  private var ahead: VideoSample?,
  private val release: (() -> Unit)? = null,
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
    release?.invoke()
  }

  companion object {
    suspend fun open(
      clip: RenderedClip,
      framesOf: suspend (RenderedClip) -> FrameStream?,
      stills: StillSamples? = null,
    ): ClipCursor {
      val solid = clip.source as? MediaSource.Solid
      if (solid != null) return ClipCursor(clip, clip, null, solidSample(solid))
      val still = clip.source as? MediaSource.Image
      if (still != null) {
        val opened = checkNotNull(stills) { "A still clip needs the still samples." }.open(clip, still.image)
        return ClipCursor(clip.orientedAs(opened.orientation), clip, null, opened.sample, opened.release)
      }
      val stream = framesOf(clip) ?: throw BrowserExportFailure(unreadableMessage(clip.source))
      val first =
        try {
          stream.next()
        } catch (failure: Throwable) {
          stream.close()
          throw failure
        }
      return ClipCursor(clip, clip, stream, first)
    }
  }
}

internal class LayerCursor(
  private val layer: RenderedLayer,
  private val framesOf: suspend (RenderedClip) -> FrameStream?,
  private val stills: StillSamples,
  private val forgetStill: (RenderedClip) -> Unit,
) {
  private var cursor: ClipCursor? = null

  suspend fun sideAt(
    slot: Long,
    frameRate: FrameRate,
  ): LayerSide? {
    val clip = layer.clipAt(slot)
    if (clip == null) {
      close()
      return null
    }
    val open =
      cursor?.takeIf { it.origin === clip } ?: run {
        close()
        ClipCursor.open(clip, framesOf, stills).also { cursor = it }
      }
    val frame =
      open.sampleAt(clip.sourceUsOf(slot - clip.firstSlot, frameRate))
        ?: throw BrowserExportFailure(unreadableMessage(clip.source))
    return LayerSide(layer, open.clip, frame)
  }

  fun close() {
    cursor?.let {
      it.close()
      if (it.clip.source is MediaSource.Image) forgetStill(it.clip)
    }
    cursor = null
  }
}
