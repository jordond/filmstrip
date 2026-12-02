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
import android.view.View
import androidx.core.graphics.createBitmap
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.transformer.CompositionPlayer
import dev.jordond.filmstrip.geometry.Size
import androidx.media3.common.util.Size as Media3Size

@ExperimentalApi
internal interface PreviewTarget {
  val view: View

  val showsSdrOnly: Boolean

  fun applyTo(player: CompositionPlayer)

  fun clearFrom(player: CompositionPlayer)

  fun fixBuffer(size: Size)

  fun listen(onChanged: (SurfaceChange) -> Unit)

  fun stopListening()

  fun release(player: CompositionPlayer?)

  fun capture(onFrame: (Bitmap?) -> Unit)
}

@ExperimentalApi
internal class SurfaceViewTarget(
  override val view: SurfaceView,
) : PreviewTarget {
  override val showsSdrOnly: Boolean get() = false

  private var resizes: SurfaceHolder.Callback? = null

  override fun applyTo(player: CompositionPlayer) {
    player.setVideoSurfaceView(view)
  }

  override fun clearFrom(player: CompositionPlayer) {
    player.clearVideoSurfaceView(view)
  }

  override fun fixBuffer(size: Size) {
    view.holder.setFixedSize(size.width, size.height)
  }

  override fun listen(onChanged: (SurfaceChange) -> Unit) {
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
          onChanged(SurfaceChange.Handed)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
          onChanged(SurfaceChange.Lost)
        }
      }
    resizes = callback
    view.holder.addCallback(callback)
  }

  override fun stopListening() {
    resizes?.let(view.holder::removeCallback)
    resizes = null
  }

  override fun release(player: CompositionPlayer?) {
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
  override val view: TextureView,
  private val handler: Handler,
  private val main: Handler = MAIN_HANDLER,
  private val newSurface: (SurfaceTexture) -> Surface = ::Surface,
) : PreviewTarget {
  override val showsSdrOnly: Boolean get() = true

  private var standing: CompositionPlayer? = null
  private var surface: Surface? = null
  private var outputSize: Size? = null
  private var handed = false

  @Volatile
  private var buffer: Size? = null

  @Volatile
  private var onChanged: ((SurfaceChange) -> Unit)? = null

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
        onChanged?.invoke(SurfaceChange.Handed)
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
        onChanged?.invoke(SurfaceChange.Shape)
      }

      override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        val posted =
          handler.post {
            drop()
            texture.release()
          }
        if (posted) onChanged?.invoke(SurfaceChange.Lost)
        return !posted
      }

      override fun onSurfaceTextureUpdated(texture: SurfaceTexture): Unit = Unit
    }

  override fun applyTo(player: CompositionPlayer) {
    standing = player
    hand()
  }

  override fun clearFrom(player: CompositionPlayer) {
    val held = surface
    if (handed && held != null) player.clearVideoSurface(held)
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

  override fun listen(onChanged: (SurfaceChange) -> Unit) {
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

  override fun release(player: CompositionPlayer?) {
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
    player.setVideoSurface(to, Media3Size(size.width, size.height))
    handed = true
  }

  private fun drop() {
    val held = surface ?: return
    if (handed) standing?.clearVideoSurface(held)
    handed = false
    held.release()
    surface = null
  }
}

private val MAIN_HANDLER by lazy { Handler(Looper.getMainLooper()) }
