package dev.jordond.filmstrip.player.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal interface PumpClock {
  fun begin(at: Duration)

  fun resume(
    shown: Duration,
    next: Duration,
  )

  fun untilDue(position: Duration): Duration
}

internal class MonotonicPumpClock(
  private val source: TimeSource = TimeSource.Monotonic,
) : PumpClock {
  private var mark: TimeMark = source.markNow()
  private var at: Duration = Duration.ZERO

  override fun begin(at: Duration) {
    this.at = at
    mark = source.markNow()
  }

  fun now(): Duration = at + mark.elapsedNow()

  override fun resume(
    shown: Duration,
    next: Duration,
  ) = begin(next)

  override fun untilDue(position: Duration): Duration = position - now()
}

internal class LineClock(
  private val sink: PreviewAudioSink,
  private val fallback: MonotonicPumpClock,
  private val source: TimeSource,
  private val written: () -> Long,
  private val stalled: () -> Unit,
) : PumpClock {
  @Volatile
  private var playing = false

  @Volatile
  private var handOverAsked = false

  private var handedOver = false
  private var counting = false
  private var base = Duration.ZERO
  private var seen = 0L
  private var seenAt: TimeMark = source.markNow()
  private var last = Duration.ZERO

  fun linePlaying() {
    playing = true
  }

  fun lineStopped() {
    playing = false
  }

  fun handOver() {
    handOverAsked = true
  }

  override fun begin(at: Duration) = anchor(at, at)

  override fun resume(
    shown: Duration,
    next: Duration,
  ) = anchor(shown, next)

  private fun anchor(
    lineAt: Duration,
    fallbackAt: Duration,
  ) {
    fallback.begin(fallbackAt)
    last = lineAt
    base = lineAt - sink.playedFrames.toDuration()
    seen = sink.playedFrames
    seenAt = source.markNow()
    counting = false
  }

  private fun onLine(): Boolean {
    if (!handedOver && handOverAsked && playing) {
      handedOver = true
      fallback.begin(last)
    }
    val on = playing && !handedOver
    if (on && !counting) {
      seen = sink.playedFrames
      seenAt = source.markNow()
    }
    counting = on
    return on
  }

  private fun now(): Duration {
    if (!onLine()) return fallback.now().also { last = maxOf(last, it) }
    val played = sink.playedFrames
    if (played != seen) {
      seen = played
      seenAt = source.markNow()
    } else if (seenAt.elapsedNow() > STALL && written() - played >= CHUNK_FRAMES) {
      handedOver = true
      counting = false
      fallback.begin(last)
      stalled()
      return last
    }
    val since = minOf(seenAt.elapsedNow(), CHUNK)
    return maxOf(last, base + played.toDuration() + since).also { last = it }
  }

  override fun untilDue(position: Duration): Duration {
    val ahead = position - now()
    return if (playing && !handedOver) minOf(ahead, POLL) else ahead
  }

  private companion object {
    const val CHUNK_FRAMES = 512L

    val CHUNK = framesToDuration(CHUNK_FRAMES)

    val POLL = 2.milliseconds

    val STALL = 500.milliseconds
  }
}

private fun Long.toDuration(): Duration = framesToDuration(this)

private fun framesToDuration(frames: Long): Duration = (frames * 1_000_000_000L / SINK_RATE).nanoseconds

internal class LineGate(
  private val sink: PreviewAudioSink,
  private val line: LineClock,
  private val wanted: kotlinx.coroutines.flow.StateFlow<Boolean>,
  private val buffered: java.util.concurrent.atomic.AtomicLong,
) {
  private var playing = false

  fun settle() {
    val play = wanted.value && buffered.get() >= START_FRAMES
    if (play == playing) return
    playing = play
    if (play) {
      sink.start()
      line.linePlaying()
    } else {
      sink.stop()
      line.lineStopped()
    }
  }

  companion object {
    const val START_FRAMES = 1024L
  }
}
