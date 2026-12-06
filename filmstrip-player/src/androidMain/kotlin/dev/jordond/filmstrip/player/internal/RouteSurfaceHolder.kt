package dev.jordond.filmstrip.player.internal

import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.Volatile

internal sealed interface RouteSurfaceHolder : SurfaceHolder {
  val kind: PreviewTargetKind
}

internal class SurfaceViewRouteHolder(
  view: SurfaceView,
  private val main: Handler,
) : RouteSurfaceHolder {
  override val kind: PreviewTargetKind get() = PreviewTargetKind.SurfaceView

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

internal class BareSurfaceRouteHolder(
  private val handler: Handler,
) : RouteSurfaceHolder {
  override val kind: PreviewTargetKind get() = PreviewTargetKind.BareSurface

  private val callbacks = CopyOnWriteArrayList<SurfaceHolder.Callback>()

  @Volatile
  private var surface: Surface? = null

  @Volatile
  private var consumer: Size = Size(0, 0)

  @Volatile
  private var fixed: Size? = null

  @Volatile
  private var format: Int = PixelFormat.UNKNOWN

  val size: Size get() = fixed ?: consumer

  fun create(
    surface: Surface,
    consumer: Size,
  ) {
    this.surface = surface
    this.consumer = consumer
    handler.post {
      callbacks.forEach { it.surfaceCreated(this) }
    }
    changed()
  }

  fun destroy() {
    if (surface == null) return
    surface = null
    handler.post {
      callbacks.forEach { it.surfaceDestroyed(this) }
    }
  }

  override fun addCallback(callback: SurfaceHolder.Callback) {
    callbacks.addIfAbsent(callback)
  }

  override fun removeCallback(callback: SurfaceHolder.Callback) {
    callbacks.remove(callback)
  }

  override fun isCreating(): Boolean = false

  @Suppress("OVERRIDE_DEPRECATION")
  override fun setType(type: Int): Unit = Unit

  override fun setFixedSize(
    width: Int,
    height: Int,
  ) {
    fixed = Size(width, height)
    changed()
  }

  override fun setSizeFromLayout() {
    fixed = null
    changed()
  }

  override fun setFormat(format: Int) {
    this.format = format
    changed()
  }

  override fun setKeepScreenOn(screenOn: Boolean): Unit = Unit

  override fun lockCanvas(): Canvas? = lockCanvas(null)

  override fun lockCanvas(dirty: Rect?): Canvas? = surface?.takeIf { it.isValid }?.lockCanvas(dirty)

  override fun unlockCanvasAndPost(canvas: Canvas) {
    surface?.unlockCanvasAndPost(canvas)
  }

  override fun getSurfaceFrame(): Rect = size.let { Rect(0, 0, it.width, it.height) }

  override fun getSurface(): Surface? = surface

  private fun changed() {
    if (surface == null) return
    handler.post {
      if (surface == null) return@post
      val now = size
      callbacks.forEach { it.surfaceChanged(this, format, now.width, now.height) }
    }
  }
}
