@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.transform.internal.NEAREST_FRAME_TIE
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import dev.jordond.filmstrip.transform.internal.shutterReference
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class ShownFrame(
  val sample: VideoSample,
  val reference: VideoSample? = null,
) {
  fun close() {
    sample.close()
    reference?.close()
  }
}

internal fun referenceOf(
  frames: List<VideoSample>,
  shown: VideoSample,
  blursFrom: Duration?,
): VideoSample? {
  if (blursFrom == null) return null
  val index = frames.indexOfFirst { it === shown }
  return shutterReference(frames.map { it.time }, index, blursFrom)?.let(frames::get)
}

internal fun ArrayDeque<VideoSample>.dropSpent(
  sourceUs: Double,
  blursFrom: Duration?,
): Int {
  var dropped = 0
  val current = lastOrNull { it.microsecondTimestamp <= sourceUs } ?: return dropped
  val spent = if (blursFrom == null) current.time else current.time - FULL_SHUTTER + NEAREST_FRAME_TIE
  while (size > 1 && this[1].time <= spent) {
    removeFirst().close()
    dropped++
  }
  return dropped
}

internal fun referenceReachOf(
  shown: VideoSample,
  blursFrom: Duration,
): Double = maxOf(blursFrom, shown.time - SHUTTER_REACH).microseconds()

internal val VideoSample.time: Duration get() = microsecondTimestamp.microseconds

internal class FrameRun(
  private val stream: FrameStream?,
  private var ahead: VideoSample?,
  private val startUs: Double,
  private val blursFrom: Duration?,
) {
  private val passed = ArrayDeque<VideoSample>()
  private var dropped = 0
  private var closed = false

  suspend fun frameAt(sourceUs: Double): ShownFrame? {
    while (true) {
      val next = ahead
      if (next == null || next.microsecondTimestamp > sourceUs) break
      ahead = null
      passed.addLast(next)
      dropped += passed.dropSpent(sourceUs, blursFrom)
      ahead = stream?.next()
    }
    val shown = nearerOf(passed.lastOrNull(), ahead, sourceUs) ?: return null
    return ShownFrame(shown, referenceOf(passed + listOfNotNull(ahead), shown, blursFrom))
  }

  fun sawEnough(frame: ShownFrame): Boolean =
    blursFrom == null ||
      frame.reference != null ||
      dropped > 0 ||
      startUs <= referenceReachOf(frame.sample, blursFrom)

  fun close(keeping: ShownFrame? = null) {
    if (closed) return
    closed = true
    (passed + listOfNotNull(ahead)).filterNot { it === keeping?.sample || it === keeping?.reference }.forEach {
      it.close()
    }
    stream?.close()
  }

  companion object {
    suspend fun open(
      stream: FrameStream,
      startUs: Double,
      blursFrom: Duration?,
    ): FrameRun {
      val first =
        try {
          stream.next()
        } catch (failure: Throwable) {
          stream.close()
          throw failure
        }
      return FrameRun(stream, first, startUs, blursFrom)
    }
  }
}
