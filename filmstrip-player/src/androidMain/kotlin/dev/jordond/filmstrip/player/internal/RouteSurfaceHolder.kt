package dev.jordond.filmstrip.player.internal

import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.util.concurrent.ConcurrentHashMap

internal class SurfaceViewRouteHolder(
  view: SurfaceView,
  private val main: Handler,
) : SurfaceHolder {
  private val real: SurfaceHolder = view.holder
  private val forwards = ConcurrentHashMap<SurfaceHolder.Callback, SurfaceHolder.Callback>()

  override fun addCallback(callback: SurfaceHolder.Callback) {
    val forward = Forward(this, callback)
    if (forwards.putIfAbsent(callback, forward) == null) real.addCallback(forward)
  }

  override fun removeCallback(callback: SurfaceHolder.Callback) {
    forwards.remove(callback)?.let(real::removeCallback)
  }

  override fun isCreating(): Boolean = real.isCreating

  @Suppress("OVERRIDE_DEPRECATION")
  override fun setType(type: Int): Unit = Unit

  override fun setFixedSize(
    width: Int,
    height: Int,
  ) {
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
    private val outer: SurfaceHolder,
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
      callback.surfaceChanged(outer, format, width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
      callback.surfaceDestroyed(outer)
    }
  }
}
