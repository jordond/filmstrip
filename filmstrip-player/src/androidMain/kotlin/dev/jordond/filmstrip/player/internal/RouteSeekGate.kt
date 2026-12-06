package dev.jordond.filmstrip.player.internal

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.video.AsyncFrame
import androidx.media3.common.video.FrameProcessor
import androidx.media3.common.video.FrameWriter
import androidx.media3.effect.DefaultGlFrameProcessor.KEY_FRAME_DISCONTINUITY_NUMBER
import java.util.concurrent.Executor
import kotlin.concurrent.Volatile

internal class RouteSeekGate(
  private val post: (Runnable) -> Unit,
) {
  private var serial = 0

  @Volatile
  private var handed = 0

  @Volatile
  private var wanted = 0

  private var waiting = false

  private var pendingSerial = 0

  private var pendingMs: Long? = null

  private var player: Player? = null

  private val afterHand = mutableListOf<() -> Unit>()

  private var lastStream = Int.MIN_VALUE

  private var showing = 0

  private val inFlight = ArrayDeque<InFlightFrame>()

  fun queued(contentTimeUs: Long) {
    synchronized(inFlight) { inFlight.addLast(InFlightFrame(contentTimeUs, showing)) }
  }

  fun refused(count: Int) {
    synchronized(inFlight) { repeat(minOf(count, inFlight.size)) { inFlight.removeLast() } }
  }

  fun drawsWantedSeek(contentTimeUs: Long): Boolean {
    val stream =
      synchronized(inFlight) {
        val at = inFlight.indexOfLast { it.contentTimeUs == contentTimeUs }
        if (at < 0) return true
        repeat(at) { inFlight.removeFirst() }
        inFlight.first().stream
      }
    return stream == wanted
  }

  fun seekTo(
    player: Player,
    positionMs: Long,
    then: () -> Unit = {},
  ) {
    this.player = player
    val asked = ++serial
    wanted = asked
    if (waiting) {
      pendingSerial = asked
      pendingMs = positionMs
      afterHand += then
      return
    }
    if (player.skipsSeekTo(positionMs)) {
      wanted = handed
    } else {
      hand(player, asked, positionMs)
    }
    then()
  }

  fun admits(discontinuity: Int): Boolean {
    if (discontinuity != C.INDEX_UNSET && discontinuity > lastStream) {
      lastStream = discontinuity
      val started = handed
      showing = started
      post { streamStarted(started) }
    }
    return showing == wanted
  }

  fun reset() {
    waiting = false
    pendingMs = null
    afterHand.clear()
    wanted = handed
  }

  private fun streamStarted(started: Int) {
    if (!waiting || started != handed) return
    waiting = false
    val standing = player ?: return
    val positionMs = pendingMs ?: return
    if (standing.skipsSeekTo(positionMs)) {
      hand(standing, ++serial, seekNudgeMs(positionMs))
      return
    }
    pendingMs = null
    hand(standing, pendingSerial, positionMs)
    val then = afterHand.toList()
    afterHand.clear()
    then.forEach { it() }
  }

  private fun hand(
    player: Player,
    asked: Int,
    positionMs: Long,
  ) {
    handed = asked
    waiting = true
    player.seekTo(positionMs)
  }
}

private class InFlightFrame(
  val contentTimeUs: Long,
  val stream: Int,
)

internal fun behindMedia3Release(
  onPlayback: (Runnable) -> Unit,
  onApplication: (Runnable) -> Unit,
): (Runnable) -> Unit = { task -> onPlayback { onApplication(task) } }

@ExperimentalApi
internal class GatedFrameProcessor(
  private val processor: FrameProcessor,
  private val gate: RouteSeekGate,
  private val listenerExecutor: Executor,
  private val listener: FrameProcessor.Listener,
  private val output: FrameWriter,
  private val drawsToSurface: () -> Boolean,
  private val onStream: (Int) -> Unit = {},
) : FrameProcessor by processor {
  private var queuedStream = C.INDEX_UNSET

  override fun signalEndOfStream() {
    if (drawsToSurface()) processor.signalEndOfStream() else output.signalEndOfStream()
  }

  override fun queue(frames: List<AsyncFrame>): Boolean {
    val discontinuity =
      (
        frames
          .firstOrNull()
          ?.frame
          ?.metadata
          ?.get(KEY_FRAME_DISCONTINUITY_NUMBER) as? Number
      )?.toInt()
        ?: C.INDEX_UNSET
    val admitted = gate.admits(discontinuity)
    if (admitted && drawsToSurface()) {
      if (discontinuity != C.INDEX_UNSET && discontinuity > queuedStream) {
        queuedStream = discontinuity
        onStream(discontinuity)
      }
      frames.forEach { gate.queued(it.frame.contentTimeUs) }
      val accepted = processor.queue(frames)
      if (!accepted) gate.refused(frames.size)
      return accepted
    }
    frames.forEach { dropped ->
      listenerExecutor.execute { listener.onFrameProcessed(dropped.frame, dropped.acquireFence) }
    }
    return true
  }
}
