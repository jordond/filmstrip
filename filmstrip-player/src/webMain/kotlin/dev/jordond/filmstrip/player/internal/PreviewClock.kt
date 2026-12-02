package dev.jordond.filmstrip.player.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal interface PreviewClock {
  val position: Duration

  val isRunning: Boolean

  fun start(from: Duration)

  fun stop()

  fun moveTo(position: Duration)
}

internal class MonotonicClock : PreviewClock {
  private var anchorMillis = 0.0
  private var anchorPosition = Duration.ZERO
  private var running = false

  override val isRunning: Boolean get() = running

  override val position: Duration
    get() = if (running) anchorPosition + (performance.now() - anchorMillis).milliseconds else anchorPosition

  override fun start(from: Duration) {
    anchorPosition = from
    anchorMillis = performance.now()
    running = true
  }

  override fun stop() {
    anchorPosition = position
    running = false
  }

  override fun moveTo(position: Duration) {
    anchorPosition = position
    anchorMillis = performance.now()
  }
}

internal class AudioClock(
  private val graphPosition: () -> Duration,
  private val graphRunning: () -> Boolean,
) : PreviewClock {
  private var held = Duration.ZERO
  private var running = false

  override val isRunning: Boolean get() = running && graphRunning()

  override val position: Duration get() = if (running) graphPosition() else held

  override fun start(from: Duration) {
    held = from
    running = true
  }

  override fun stop() {
    held = position
    running = false
  }

  override fun moveTo(position: Duration) {
    held = position
    running = false
  }
}
