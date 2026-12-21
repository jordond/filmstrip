@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.time.Duration

internal class FrameWindow(
  private val capacity: Int,
) {
  private val frames = ArrayDeque<VideoSample>()
  private var stream: FrameStream? = null
  private var drained = false
  private var generation = 0
  private var knownFromUs = 0.0
  private var playheadUs = 0.0

  var key: ClipKey? = null
    private set

  var blursFrom: Duration? = null
    private set

  var opened: Int = 0
    private set

  var closed: Int = 0
    private set

  val size: Int get() = frames.size

  fun holds(key: ClipKey): Boolean = this.key == key && (frames.isNotEmpty() || !drained)

  fun startsAfter(sourceUs: Double): Boolean = frames.firstOrNull()?.let { it.microsecondTimestamp > sourceUs } == true

  fun seat(
    key: ClipKey,
    stream: FrameStream,
    startUs: Double = 0.0,
    blursFrom: Duration? = null,
  ) {
    clear()
    this.key = key
    this.stream = stream
    this.blursFrom = blursFrom
    knownFromUs = startUs
    playheadUs = startUs
    drained = false
  }

  suspend fun advanceTo(sourceUs: Double) {
    dropBehind(sourceUs)
    while (!drained && (frames.isEmpty() || frames.last().microsecondTimestamp <= sourceUs)) {
      if (ahead >= capacity) break
      if (!pull()) break
      if (blursFrom != null) dropBehind(sourceUs)
    }
  }

  fun reaches(sourceUs: Double): Boolean =
    drained || frames.lastOrNull()?.let { it.microsecondTimestamp > sourceUs } == true

  suspend fun fill() {
    while (!drained && ahead < capacity) {
      if (!pull()) break
    }
  }

  fun nearest(sourceUs: Double): VideoSample? {
    val first = frames.firstOrNull() ?: return null
    if (first.microsecondTimestamp > sourceUs) return null

    var index = 1
    var current = first
    while (index < frames.size && frames[index].microsecondTimestamp <= sourceUs) {
      current = frames[index]
      index++
    }
    return nearerOf(current, frames.getOrNull(index), sourceUs)
  }

  fun shownAt(sourceUs: Double): ShownFrame? {
    val shown = nearest(sourceUs) ?: return null
    val from = blursFrom ?: return ShownFrame(shown)
    val reference = referenceOf(frames, shown, from)
    val known = reference != null || knownFromUs <= referenceReachOf(shown, from)
    return if (known) ShownFrame(shown, reference) else null
  }

  fun clear() {
    generation++
    stream?.close()
    stream = null
    drained = false
    key = null
    blursFrom = null
    while (frames.isNotEmpty()) closeFront()
  }

  private suspend fun pull(): Boolean {
    val open = stream ?: return false
    val at = generation
    val sample = open.next()
    if (at != generation) {
      sample?.also {
        opened++
        it.close()
        closed++
      }
      return false
    }
    if (sample == null) {
      drained = true
      return false
    }
    opened++
    frames.addLast(sample)
    return true
  }

  private val ahead: Int
    get() = if (blursFrom == null) frames.size else frames.size - frames.count { it.microsecondTimestamp < playheadUs }

  private fun dropBehind(sourceUs: Double) {
    playheadUs = sourceUs
    val dropped = frames.dropSpent(sourceUs, blursFrom)
    closed += dropped
    if (dropped > 0) knownFromUs = frames.first().microsecondTimestamp
  }

  private fun closeFront() {
    frames.removeFirst().close()
    closed++
  }
}

internal data class ClipKey(
  val track: Int,
  val clip: Int,
)
