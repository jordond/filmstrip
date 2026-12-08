package dev.jordond.filmstrip.media3.internal.still

import android.opengl.GLES20
import androidx.media3.common.util.GlUtil
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effects.overlay.StillTarget
import dev.jordond.filmstrip.geometry.Size
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * What a still may be decoded to on this device.
 *
 * @property side The most pixels a still has on a side.
 * @property measured True when [side] is this device's GL max texture size, false when it is media3's bitmap decoding
 *   size, which stands in when no GL context could be made.
 */
@InternalFilmstripApi
public class StillTexture(
  public val side: Int,
  public val measured: Boolean,
) {
  /**
   * The size the decode reduces a still to.
   */
  public val target: StillTarget get() = StillTarget(side, ANDROID_HEAP_STILL_TEXELS)
}

/**
 * The most pixels a decoded still has in all, which is what the Java heap of an app holds while a still is decoded.
 */
@InternalFilmstripApi
public val ANDROID_HEAP_STILL_TEXELS: Long = 12_000_000L

/**
 * The [StillTexture] of this device, read from GL once.
 */
@InternalFilmstripApi
public fun deviceStillTexture(): StillTexture = measuredTexture

private val measuredTexture: StillTexture by lazy {
  val side = runCatching { glMaxTextureSide() }.getOrNull()?.takeIf { it > 0 }
  StillTexture(side ?: GlUtil.MAX_BITMAP_DECODING_SIZE, measured = side != null)
}

private fun glMaxTextureSide(): Int {
  val display = GlUtil.getDefaultEglDisplay()
  val context = GlUtil.createEglContext(display)
  try {
    val surface = GlUtil.createFocusedPlaceholderEglSurface(context, display)
    try {
      val side = IntArray(1)
      GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, side, 0)
      return side[0]
    } finally {
      GlUtil.destroyEglSurface(display, surface)
    }
  } finally {
    GlUtil.destroyEglContext(display, context)
  }
}

/**
 * The limit reported when a still of [stored] px is decoded at [drawn] px so this device can draw it.
 */
@InternalFilmstripApi
public fun androidStillClamp(
  stored: Size,
  drawn: Size,
  texture: StillTexture,
): Degradation =
  Degradation(
    DegradationReason.ResolutionClamped,
    "${if (texture.measured) "This device" else "media3"} draws a picture no longer than ${texture.side} px on a " +
      "side, and a still is decoded to at most $ANDROID_HEAP_STILL_TEXELS px in all to fit the memory an app has, " +
      "so a still of ${stored.width}x${stored.height} px was decoded at ${drawn.width}x${drawn.height} px.",
  )

internal object StillDecodeThread {
  val executor: ListeningExecutorService =
    MoreExecutors.listeningDecorator(
      ThreadPoolExecutor(1, 1, IDLE_SECONDS, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "filmstrip-still-decode").apply { isDaemon = true }
      }.apply { allowCoreThreadTimeOut(true) },
    )

  private const val IDLE_SECONDS = 30L
}
