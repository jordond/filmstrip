package dev.jordond.filmstrip.player.internal

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.core.graphics.createBitmap
import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind

@ExperimentalApi
internal interface PreviewTarget {
  val key: Any

  val showsSdrOnly: Boolean

  val kind: PreviewTargetKind

  fun routeHolder(): SurfaceHolder?

  fun applyTo(player: PreviewOutput)

  fun clearFrom(player: PreviewOutput)

  fun replacedBy(
    next: PreviewTarget,
    player: PreviewOutput,
  ): Unit = Unit

  fun fixBuffer(size: Size)

  fun listen(onChanged: (change: SurfaceChange, buffer: Size?) -> Unit)

  fun stopListening()

  fun release(player: PreviewOutput?)

  fun capture(onFrame: (Bitmap?) -> Unit)
}

@ExperimentalApi
internal class SurfaceViewTarget(
  val view: SurfaceView,
  private val output: RouteOutput = RouteOutput(),
) : PreviewTarget {
  override val key: Any get() = view

  override val showsSdrOnly: Boolean get() = false

  override val kind: PreviewTargetKind get() = PreviewTargetKind.SurfaceView

  private var resizes: SurfaceHolder.Callback? = null

  private val route by lazy { SurfaceViewRouteHolder(view, MAIN_HANDLER, output) }

  override fun routeHolder(): SurfaceHolder = route

  override fun applyTo(player: PreviewOutput) {
    player.setHolder(route)
  }

  override fun clearFrom(player: PreviewOutput) {
    player.clearHolder(route)
  }

  override fun fixBuffer(size: Size) {
    view.holder.setFixedSize(size.width, size.height)
  }

  override fun listen(onChanged: (change: SurfaceChange, buffer: Size?) -> Unit) {
    stopListening()
    val callback =
      object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder): Unit = Unit

        override fun surfaceChanged(
          holder: SurfaceHolder,
          format: Int,
          width: Int,
          height: Int,
        ) {
          onChanged(SurfaceChange.Handed, Size(width, height))
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
          onChanged(SurfaceChange.Lost, null)
        }
      }
    resizes = callback
    view.holder.addCallback(callback)
  }

  override fun stopListening() {
    resizes?.let(view.holder::removeCallback)
    resizes = null
  }

  override fun release(player: PreviewOutput?) {
    stopListening()
  }

  override fun capture(onFrame: (Bitmap?) -> Unit) {
    val width = view.width
    val height = view.height
    if (width <= 0 || height <= 0 || !view.holder.surface.isValid) {
      onFrame(null)
      return
    }

    val frame = createBitmap(width, height)
    try {
      PixelCopy.request(
        view,
        frame,
        { result -> onFrame(frame.takeIf { result == PixelCopy.SUCCESS }) },
        MAIN_HANDLER,
      )
    } catch (_: IllegalArgumentException) {
      onFrame(null)
    }
  }
}

@ExperimentalApi
internal class TextureViewTarget(
  val view: TextureView,
  private val handler: Handler,
  private val main: Handler = MAIN_HANDLER,
  private val newSurface: (SurfaceTexture) -> Surface = ::Surface,
) : PreviewTarget {
  override val key: Any get() = view

  override val showsSdrOnly: Boolean get() = true

  override val kind: PreviewTargetKind get() = PreviewTargetKind.TextureView

  override fun routeHolder(): SurfaceHolder? = null

  private var standing: PreviewOutput? = null
  private var surface: Surface? = null
  private var outputSize: Size? = null
  private var handed = false

  @Volatile
  private var buffer: Size? = null

  @Volatile
  private var onChanged: ((SurfaceChange, Size?) -> Unit)? = null

  @Volatile
  private var following = false

  private val textures =
    object : TextureView.SurfaceTextureListener {
      override fun onSurfaceTextureAvailable(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
      ) {
        take(texture, width, height)
        onChanged?.invoke(SurfaceChange.Handed, null)
      }

      override fun onSurfaceTextureSizeChanged(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
      ) {
        val fixed = buffer
        if (fixed != null) {
          texture.setDefaultBufferSize(fixed.width, fixed.height)
        } else {
          handler.post { outputSize = Size(width, height) }
        }
        onChanged?.invoke(SurfaceChange.Shape, null)
      }

      override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        val posted =
          handler.post {
            drop()
            texture.release()
          }
        if (posted) onChanged?.invoke(SurfaceChange.Lost, null)
        return !posted
      }

      override fun onSurfaceTextureUpdated(texture: SurfaceTexture): Unit = Unit
    }

  override fun applyTo(player: PreviewOutput) {
    standing = player
    hand()
  }

  override fun clearFrom(player: PreviewOutput) {
    val held = surface
    if (handed && held != null) player.clear(held)
    handed = false
    standing = null
  }

  override fun fixBuffer(size: Size) {
    buffer = size
    view.surfaceTexture?.setDefaultBufferSize(size.width, size.height)
    handler.post {
      outputSize = size
      hand()
    }
  }

  override fun listen(onChanged: (change: SurfaceChange, buffer: Size?) -> Unit) {
    this.onChanged = onChanged
    following = true
    main.post {
      if (!following) return@post
      view.surfaceTextureListener = textures
      view.surfaceTexture?.let { take(it, view.width, view.height) }
    }
  }

  override fun stopListening() {
    unfollow()
    handler.post { drop() }
  }

  override fun release(player: PreviewOutput?) {
    unfollow()
    player?.let(::clearFrom)
    drop()
  }

  override fun capture(onFrame: (Bitmap?) -> Unit) {
    main.post { onFrame(if (view.isAvailable) view.bitmap else null) }
  }

  private fun unfollow() {
    following = false
    onChanged = null
    main.post { if (view.surfaceTextureListener === textures) view.surfaceTextureListener = null }
  }

  private fun take(
    texture: SurfaceTexture,
    width: Int,
    height: Int,
  ) {
    val fixed = buffer
    if (fixed != null) texture.setDefaultBufferSize(fixed.width, fixed.height)
    val size = fixed ?: Size(width, height)
    handler.post {
      if (!following) return@post
      drop()
      surface = newSurface(texture)
      outputSize = size
      hand()
    }
  }

  private fun hand() {
    val player = standing ?: return
    val to = surface ?: return
    val size = outputSize?.takeIf { it.width > 0 && it.height > 0 } ?: return
    player.set(to, size)
    handed = true
  }

  private fun drop() {
    val held = surface ?: return
    if (handed) standing?.clear(held)
    handed = false
    held.release()
    surface = null
  }
}

@ExperimentalApi
internal class SurfaceTarget(
  val surface: Surface,
  val size: Size,
) : PreviewTarget {
  override val key: Any get() = this

  override val showsSdrOnly: Boolean get() = true

  override val kind: PreviewTargetKind get() = PreviewTargetKind.Surface

  override fun routeHolder(): SurfaceHolder? = null

  override fun applyTo(player: PreviewOutput) {
    player.set(surface, size)
  }

  override fun clearFrom(player: PreviewOutput) {
    player.clear(surface)
  }

  override fun replacedBy(
    next: PreviewTarget,
    player: PreviewOutput,
  ) {
    if ((next as? SurfaceTarget)?.surface !== surface) clearFrom(player)
  }

  override fun fixBuffer(size: Size): Unit = Unit

  override fun listen(onChanged: (change: SurfaceChange, buffer: Size?) -> Unit): Unit = Unit

  override fun stopListening(): Unit = Unit

  override fun release(player: PreviewOutput?) {
    player?.let(::clearFrom)
  }

  override fun capture(onFrame: (Bitmap?) -> Unit) {
    if (!surface.isValid) {
      onFrame(null)
      return
    }

    try {
      val frame = createBitmap(size.width, size.height)
      PixelCopy.request(
        surface,
        frame,
        { result -> onFrame(frame.takeIf { result == PixelCopy.SUCCESS }) },
        MAIN_HANDLER,
      )
    } catch (_: IllegalArgumentException) {
      onFrame(null)
    } catch (_: OutOfMemoryError) {
      onFrame(null)
    }
  }
}

private val MAIN_HANDLER by lazy { Handler(Looper.getMainLooper()) }
