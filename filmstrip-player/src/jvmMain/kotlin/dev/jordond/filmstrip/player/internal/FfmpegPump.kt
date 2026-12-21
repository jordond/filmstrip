package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.diagnostics.attachFailure
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.ffmpeg.internal.failure.ffmpegExitFailure
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewAudioStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.transform.internal.videoSlots
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.TimeSource

internal class FfmpegPump(
  private val scope: CoroutineScope,
  private val planner: FfmpegPreviewPlanner,
  private val plan: () -> PreviewPlan?,
  private val composition: () -> Composition?,
  private val wanted: StateFlow<Boolean>,
  private val ends: FfmpegRangeEnd,
  private val show: (PreviewFrame) -> Unit,
  private val fail: (PlaybackError) -> Unit,
  private val failProcess: (PlaybackError) -> Unit,
  private val audio: EngineAudio? = null,
) {
  private var job: Job? = null
  private val retired = mutableListOf<Job>()
  private var stream: PreviewStream? = null
  private var generation = 0

  private val parked = MutableStateFlow(NONE_PARKED)

  private var carriesAudio = false

  val isRunning: Boolean get() = job?.isActive == true

  val isAudible: Boolean get() = isRunning && carriesAudio

  fun start(
    from: Duration,
    audible: Boolean = false,
  ) {
    stop()
    val token = ++generation
    carriesAudio = audible && audio != null
    job = scope.launch { run(token, from, carriesAudio) }
  }

  fun stop() {
    generation++
    retired.removeAll { it.isCompleted }
    job?.let {
      it.cancel()
      retired += it
    }
    job = null
    stream?.close()
    stream = null
    audio?.flush(generation)
  }

  suspend fun awaitRetired() {
    while (retired.isNotEmpty()) {
      val replaced = retired.toList()
      replaced.forEach { it.join() }
      retired.removeAll(replaced)
    }
  }

  suspend fun awaitIdle() {
    while (true) {
      awaitRetired()
      val current = job?.takeUnless { it.isCompleted } ?: break
      current.join()
    }
  }

  suspend fun awaitQuiet() {
    while (true) {
      awaitRetired()
      val current = job?.takeUnless { it.isCompleted } ?: return
      val token = generation
      if (parked.value == token) return
      coroutineScope {
        val parks = launch { parked.first { it == token } }
        select {
          current.onJoin { }
          parks.onJoin { }
        }
        parks.cancel()
      }
    }
  }

  private suspend fun run(
    token: Int,
    from: Duration,
    audible: Boolean,
  ) {
    val current = plan() ?: return
    val edit = composition() ?: return

    val sink = if (audible) audio?.sink() else null
    if (token != generation) return
    val opened =
      if (sink != null) planner.openWithAudio(current, edit, from) else planner.open(current, edit, from)
    if (token != generation) {
      (opened as? PreviewStreamResult.Opened)?.stream?.close()
      return
    }

    val open =
      when (opened) {
        is PreviewStreamResult.Refused -> {
          fail(opened.error.toPlaybackError())
          ends.settleLanding()
          return
        }
        is PreviewStreamResult.Opened -> {
          opened.stream
        }
      }

    stream = open
    val frames = Channel<PreviewFrame>(LOOK_AHEAD)

    try {
      coroutineScope {
        val reader = launch { read(open, current.frameRate, frames) }
        val feed = open.audio
        val mono = MonotonicPumpClock()
        val buffered = AtomicLong()
        val line =
          if (sink != null && feed != null) {
            LineClock(sink, mono, TimeSource.Monotonic, buffered::get) { audio?.stalled() }
          } else {
            null
          }
        val carried =
          if (line != null && feed != null && sink != null) {
            sink.flush(token)
            val gate = LineGate(sink, line, wanted, buffered)
            launch {
              launch { wanted.collect { gate.settle() } }
              carry(token, feed, sink, line, gate, buffered)
              awaitCancellation()
            }
          } else {
            null
          }
        val exit =
          async {
            reader.join()
            open.exitStatus()
          }
        present(token, from, current, open, exit, frames, line ?: mono)
        reader.cancel()
        carried?.cancel()
        exit.cancel()
      }
    } finally {
      if (stream === open) stream = null
      open.close()
    }
  }

  private suspend fun read(
    stream: PreviewStream,
    frameRate: FrameRate,
    frames: SendChannel<PreviewFrame>,
  ) {
    var slot = outputSlotOf(stream.startPosition, frameRate)
    try {
      while (true) {
        val pixels = stream.next() ?: break
        frames.send(PreviewFrame(outputSlotTime(slot, frameRate), pixels))
        slot++
      }
    } finally {
      frames.close()
    }
  }

  private suspend fun present(
    token: Int,
    from: Duration,
    current: PreviewPlan,
    stream: PreviewStream,
    exit: Deferred<Int?>,
    frames: ReceiveChannel<PreviewFrame>,
    clock: PumpClock,
  ) {
    var rebase = false
    var landed = false
    var shown = from
    var delivered = false
    val half = current.frameStep / 2

    for (frame in frames) {
      if (token != generation) return
      delivered = true
      if (frame.position < from - half) continue

      if (!landed) {
        ends.redirectOf(current)?.let { slot ->
          ends.redirect(slot, current)
          return
        }
        landed = true
        clock.begin(frame.position)
        show(frame)
        shown = frame.position
        ends.settleLanding()
        continue
      }

      if (!wanted.value) {
        rebase = true
        parked.value = token
        try {
          wanted.first { it }
        } finally {
          if (parked.value == token) parked.value = NONE_PARKED
        }
        if (token != generation) return
      }
      if (ends.reachedEnd(frame.position, current)) return

      if (rebase) {
        clock.resume(shown, frame.position)
        rebase = false
      }
      while (true) {
        val wait = clock.untilDue(frame.position)
        if (wait <= Duration.ZERO) break
        delay(wait)
        if (token != generation) return
      }
      if (token != generation) return

      show(frame)
      shown = frame.position
    }

    if (token != generation) return
    val status = exit.await()
    if (token != generation) return
    if (status != null && status != 0) {
      val error = stream.exitError(status).toPlaybackError()
      planner.components.attachFailure(error, ffmpegExitFailure(status))
      failProcess(error)
      return
    }
    if (!delivered && outputSlotOf(from, current.frameRate) < current.resolved.videoSlots) {
      failProcess(noFrameWritten(status ?: 0, stream.errors()))
      return
    }
    ends.ranOut(landed, current)
  }

  private suspend fun carry(
    token: Int,
    feed: PreviewAudioStream,
    sink: PreviewAudioSink,
    line: LineClock,
    gate: LineGate,
    buffered: AtomicLong,
  ) {
    val chunk = ByteArray(AUDIO_CHUNK_BYTES)
    val held = ByteArray(AUDIO_CHUNK_BYTES + SINK_FRAME_BYTES)
    var heldLength = 0
    try {
      while (true) {
        val read = feed.read(chunk)
        if (read <= 0) break
        chunk.copyInto(held, heldLength, 0, read)
        heldLength += read
        val usable = heldLength - heldLength % SINK_FRAME_BYTES
        if (usable == 0) continue
        audio?.scale(held, usable)
        sink.write(token, held, usable)
        buffered.addAndGet((usable / SINK_FRAME_BYTES).toLong())
        held.copyInto(held, 0, usable, heldLength)
        heldLength -= usable
        gate.settle()
      }
    } finally {
      line.handOver()
    }
  }

  private fun noFrameWritten(
    status: Int,
    errors: String,
  ): PlaybackError {
    val exited = "ffmpeg exited with status $status."
    val tail = "$NO_FRAME_WRITTEN\n$errors".trim()
    return PlaybackError.Underlying(status, "$exited\n$tail")
  }

  private companion object {
    const val NO_FRAME_WRITTEN = "The filter graph wrote no frame for a slot the plan covers."

    const val LOOK_AHEAD = 8

    const val AUDIO_CHUNK_BYTES = 8192

    const val NONE_PARKED = 0
  }
}
