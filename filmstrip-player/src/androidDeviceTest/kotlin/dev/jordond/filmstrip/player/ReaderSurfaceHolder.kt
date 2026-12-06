package dev.jordond.filmstrip.player

import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.view.Surface
import android.view.SurfaceHolder
import dev.jordond.filmstrip.geometry.Size
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.Volatile

internal class ReaderSurfaceHolder(
  private val handler: Handler,
) : SurfaceHolder {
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
