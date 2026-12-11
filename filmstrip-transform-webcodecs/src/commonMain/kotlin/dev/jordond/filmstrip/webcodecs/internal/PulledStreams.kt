@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.webcodecs.internal.failure.CodecSite
import dev.jordond.filmstrip.webcodecs.internal.failure.running
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioSample
import dev.jordond.filmstrip.webcodecs.internal.interop.MediabunnyIterator
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSampleSink
import dev.jordond.filmstrip.webcodecs.internal.interop.awaitOwned
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class PulledStream<T : JsAny>(
  private val iterator: MediabunnyIterator<T>,
  private val site: CodecSite? = null,
  private val release: (T) -> Unit,
) {
  private var finished = false

  suspend fun next(): T? {
    if (finished) return null
    val step =
      site.running {
        iterator.next().awaitOwned { late ->
          if (!late.done) late.value?.let(release)
        }
      }
    if (step.done) {
      finished = true
      return null
    }
    return step.value
  }

  fun close() {
    if (finished) return
    finished = true
    iterator.`return`(null)
  }
}

internal typealias FrameStream = PulledStream<VideoSample>

internal class FrameSampler(
  private val sink: VideoSampleSink,
  private val site: CodecSite? = null,
  private val release: (VideoSample) -> Unit = { it.close() },
) {
  /**
   * The frame presented at [timestampUs], or null before the track's first frame. Past the end of
   * the track that is the last frame.
   */
  suspend fun sampleAt(timestampUs: Double): VideoSample? =
    site.running { sink.getSample(timestampUs / MICROS_PER_SECOND).awaitOwned { late -> late?.let(release) } }

  /**
   * The frame an export draws at [timestampUs], picked by [nearerOf] from the two straddling it, up to [endUs]. Null
   * when the track has no frame there at all. The other frame is closed.
   */
  suspend fun nearestAt(
    timestampUs: Double,
    endUs: Double,
  ): VideoSample? {
    val frames = stream(timestampUs, endUs)
    try {
      return nearestOf(timestampUs, release, frames::next) ?: sampleAt(timestampUs)
    } finally {
      frames.close()
    }
  }

  suspend fun shownAt(
    timestampUs: Double,
    clip: RenderedClip,
  ): ShownFrame? {
    val blursFrom = clip.blursFrom
    if (blursFrom == null) return nearestAt(timestampUs, clip.trimEndUs)?.let { ShownFrame(it) }
    val reach = SHUTTER_REACH.microseconds()
    readAt(timestampUs, maxOf(clip.readStartUs, timestampUs - reach), clip, blursFrom) { found -> return found }
    val shown = nearestAt(timestampUs, clip.trimEndUs) ?: return null
    val start = referenceReachOf(shown, blursFrom)
    readAt(shown.microsecondTimestamp, start, clip, blursFrom) { found ->
      shown.close()
      return found
    }
    return ShownFrame(shown)
  }

  private suspend inline fun readAt(
    timestampUs: Double,
    startUs: Double,
    clip: RenderedClip,
    blursFrom: Duration,
    found: (ShownFrame) -> Unit,
  ) {
    val run = FrameRun.open(stream(startUs, clip.trimEndUs), startUs, blursFrom)
    var kept: ShownFrame? = null
    try {
      kept = run.frameAt(timestampUs)?.takeIf(run::sawEnough)
    } finally {
      run.close(kept)
    }
    kept?.let(found)
  }

  /**
   * Frames from [startUs] onwards, up to [endUs]. An [endUs] that is not finite runs to the end of
   * the track.
   */
  fun stream(
    startUs: Double,
    endUs: Double,
  ): FrameStream {
    val end = if (endUs.isFinite()) endUs / MICROS_PER_SECOND else OPEN_ENDED_SECONDS
    return FrameStream(sink.samples(startUs / MICROS_PER_SECOND, end), site, release)
  }
}

internal suspend fun nearestOf(
  timestampUs: Double,
  release: (VideoSample) -> Unit,
  next: suspend () -> VideoSample?,
): VideoSample? {
  val current = next() ?: return null
  if (current.microsecondTimestamp >= timestampUs) return current
  val ahead =
    try {
      next()
    } catch (failure: Throwable) {
      release(current)
      throw failure
    } ?: return current
  val chosen = nearerOf(current, ahead, timestampUs)
  if (chosen !== current) release(current)
  if (chosen !== ahead) release(ahead)
  return chosen
}

internal fun nearerOf(
  current: VideoSample?,
  ahead: VideoSample?,
  sourceUs: Double,
): VideoSample? {
  if (current == null || ahead == null) return current ?: ahead
  val times = listOf(current.microsecondTimestamp.microseconds, ahead.microsecondTimestamp.microseconds)
  return if (nearestSourceFrame(times, sourceUs.microseconds) == 1) ahead else current
}

internal typealias SampleStream = PulledStream<AudioSample>
