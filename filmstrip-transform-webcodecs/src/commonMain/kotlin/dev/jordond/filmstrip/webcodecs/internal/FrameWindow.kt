@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import kotlin.js.ExperimentalWasmJsInterop

internal class FrameWindow(
  private val capacity: Int,
) {
  private val frames = ArrayDeque<VideoSample>()
  private var stream: FrameStream? = null
  private var drained = false
  private var generation = 0

  var key: ClipKey? = null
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
  ) {
    clear()
    this.key = key
    this.stream = stream
    drained = false
  }

  suspend fun advanceTo(sourceUs: Double) {
    dropBehind(sourceUs)
    while (!drained && (frames.isEmpty() || frames.last().microsecondTimestamp <= sourceUs)) {
      if (frames.size >= capacity) break
      if (!pull()) break
    }
  }

  fun reaches(sourceUs: Double): Boolean =
    drained || frames.lastOrNull()?.let { it.microsecondTimestamp > sourceUs } == true

  suspend fun fill() {
    while (!drained && frames.size < capacity) {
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

  fun clear() {
    generation++
    stream?.close()
    stream = null
    drained = false
    key = null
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

  private fun dropBehind(sourceUs: Double) {
    while (frames.size > 1 && frames[1].microsecondTimestamp <= sourceUs) closeFront()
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
