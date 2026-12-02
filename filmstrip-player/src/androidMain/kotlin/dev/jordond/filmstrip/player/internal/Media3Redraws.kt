package dev.jordond.filmstrip.player.internal

import android.os.Handler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class Media3Redraws(
  private val scope: CoroutineScope,
  private val handler: Handler,
  private val playback: () -> Handler?,
  private val redraw: () -> Unit,
  private val paused: () -> Boolean,
  private val showsFrames: () -> Boolean,
  private val report: () -> Unit,
) {
  private val pending = AtomicBoolean(false)

  private val owed = AtomicInteger(NONE)

  private var asked = NONE

  @Volatile
  private var handled = NONE

  fun requestHeld() {
    if (!showsFrames() || !pending.compareAndSet(false, true)) return
    handler.post { redraw() }
  }

  fun requestChanged() {
    if (!showsFrames()) {
      report()
      return
    }
    val serial = ++asked
    owed.set(serial)
    pending.set(true)
    handler.post {
      val thread = playback()
      val mark = Runnable { handled = serial }
      val ahead = paused()
      if (ahead) thread.run(mark)
      redraw()
      if (!ahead) thread.run(mark)
    }
  }

  private fun Handler?.run(block: Runnable) {
    if (this == null) block.run() else post(block)
  }

  fun frameDrawn() {
    pending.set(false)
    val waiting = owed.get()
    if (waiting != NONE && handled >= waiting && owed.compareAndSet(waiting, NONE)) scope.launch { report() }
  }

  fun seekIssued() {
    pending.set(false)
  }

  fun surfaceDetached() {
    pending.set(false)
    if (owed.getAndSet(NONE) != NONE) report()
  }
}

private const val NONE = 0
