package dev.jordond.filmstrip.player.internal

import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.Volatile

internal class SurfaceViewRouteHolder(
  view: SurfaceView,
  private val main: Handler,
  private val output: RouteOutput = RouteOutput(),
) : SurfaceHolder {
  private val real: SurfaceHolder = view.holder
  private val forwards = ConcurrentHashMap<SurfaceHolder.Callback, SurfaceHolder.Callback>()

  @Volatile
  private var resizing = false

  override fun addCallback(callback: SurfaceHolder.Callback) {
    output.replaced()
    val forward = Forward(this, callback)
    if (forwards.putIfAbsent(callback, forward) == null) real.addCallback(forward)
  }

  override fun removeCallback(callback: SurfaceHolder.Callback) {
    output.replaced()
    forwards.remove(callback)?.let(real::removeCallback)
  }

  override fun isCreating(): Boolean = real.isCreating

  @Suppress("OVERRIDE_DEPRECATION")
  override fun setType(type: Int): Unit = Unit

  override fun setFixedSize(
    width: Int,
    height: Int,
  ) {
    resizing = true
    main.post { real.setFixedSize(width, height) }
  }

  override fun setSizeFromLayout() {
    main.post { real.setSizeFromLayout() }
  }

  override fun setFormat(format: Int) {
    main.post { real.setFormat(format) }
  }

  override fun setKeepScreenOn(screenOn: Boolean) {
    main.post { real.setKeepScreenOn(screenOn) }
  }

  override fun lockCanvas(): Canvas? = real.lockCanvas()

  override fun lockCanvas(dirty: Rect?): Canvas? = real.lockCanvas(dirty)

  override fun unlockCanvasAndPost(canvas: Canvas) {
    real.unlockCanvasAndPost(canvas)
  }

  override fun getSurfaceFrame(): Rect = real.surfaceFrame

  override fun getSurface(): Surface = real.surface

  private class Forward(
    private val outer: SurfaceViewRouteHolder,
    private val callback: SurfaceHolder.Callback,
  ) : SurfaceHolder.Callback {
    override fun surfaceCreated(holder: SurfaceHolder) {
      callback.surfaceCreated(outer)
    }

    override fun surfaceChanged(
      holder: SurfaceHolder,
      format: Int,
      width: Int,
      height: Int,
    ) {
      outer.output.steady {
        val resized = outer.resizing
        outer.resizing = false
        callback.surfaceChanged(outer, format, width, height)
        if (resized && !outer.resizing) outer.output.replaced()
      }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
      outer.output.steady {
        callback.surfaceDestroyed(outer)
        outer.output.replaced()
      }
    }
  }
}

internal class RouteOutput {
  private val lock = Any()

  private val count = AtomicInteger()

  val replacements: Int get() = count.get()

  fun replaced() {
    count.incrementAndGet()
  }

  fun <T> steady(block: () -> T): T = synchronized(lock, block)
}
