package dev.jordond.filmstrip.player.internal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.net.Uri
import android.opengl.GLES20
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.media3.common.ColorInfo
import androidx.media3.common.DebugViewProvider
import androidx.media3.common.Effect
import androidx.media3.common.Format
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.VideoFrameProcessor
import androidx.media3.common.util.ConstantRateTimestampIterator
import androidx.media3.common.util.GlUtil
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.effect.DefaultVideoFrameProcessor
import com.google.common.util.concurrent.ListenableFuture
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.bounds.PictureGrade
import dev.jordond.filmstrip.media3.internal.bounds.withNeutralGainmap
import dev.jordond.filmstrip.media3.internal.preview.Media3Readback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration

internal class Media3StillFrames(
  private val context: Context,
) {
  private val loader: DataSourceBitmapLoader by lazy {
    DataSourceBitmapLoader
      .Builder(context)
      .setBitmapFactoryOptions(decodeOptions())
      .setMaximumOutputDimension(GlUtil.MAX_BITMAP_DECODING_SIZE)
      .build()
  }

  private val held = Mutex()

  private var heldUri: Uri? = null

  private var heldPicture: Bitmap? = null

  suspend fun render(
    readback: Media3Readback,
    at: Duration,
  ): Bitmap = held.withLock { drawAt(pictureFor(readback), readback, at) }

  @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
  suspend fun renderHdr(
    readback: Media3Readback,
    at: Duration,
    transfer: HdrTransfer,
    tap: HdrTap,
  ): HdrPreviewFrame =
    held.withLock {
      val picture = pictureFor(readback)
      withContext(Dispatchers.Default) {
        val copy = picture.copyOrThrow().withNeutralGainmap()
        draw(copy, readback.effects + tap, at, PictureGrade(transfer).colorInfo) { }
        tap.frameAt(at, transfer)
      }
    }

  fun forget() {
    heldUri = null
    heldPicture = null
  }

  private suspend fun pictureFor(readback: Media3Readback): Bitmap {
    val uri = readback.span.item.pictureUri()
    heldPicture?.takeIf { heldUri == uri && !it.isRecycled }?.let { return it }
    heldPicture?.recycle()
    heldUri = uri
    return picture(readback).also { heldPicture = it }
  }

  suspend fun picture(readback: Media3Readback): Bitmap =
    withContext(Dispatchers.IO) { loader.load(readback.span.item).awaitBitmap() }

  suspend fun drawAt(
    picture: Bitmap,
    readback: Media3Readback,
    at: Duration,
  ): Bitmap =
    withContext(Dispatchers.Default) {
      draw(picture.copyOrThrow(), readback.effects, at)
    }

  private fun Bitmap.copyOrThrow(): Bitmap =
    copy(config ?: Bitmap.Config.ARGB_8888, false) ?: throw VideoFrameProcessingException(NO_COPY)

  internal suspend fun draw(
    source: Bitmap,
    effects: List<Effect>,
    at: Duration,
  ): Bitmap = draw(source, effects, at, ColorInfo.SDR_BT709_LIMITED) { readPixels() }

  private suspend fun <T> draw(
    source: Bitmap,
    effects: List<Effect>,
    at: Duration,
    output: ColorInfo,
    read: GlTextureInfo.() -> T,
  ): T {
    val drawn = CompletableDeferred<T>()
    val registered = CompletableDeferred<Unit>()

    val processor =
      DefaultVideoFrameProcessor.Factory
        .Builder()
        .setTextureOutput(
          { producer, texture, presentationTimeUs, _ ->
            try {
              drawn.complete(texture.read())
            } finally {
              producer.releaseOutputTexture(presentationTimeUs)
            }
          },
          TEXTURE_CAPACITY,
        ).build()
        .create(
          context,
          DebugViewProvider.NONE,
          output,
          RENDER_AUTOMATICALLY,
          DIRECT,
          object : VideoFrameProcessor.Listener {
            override fun onInputStreamRegistered(
              inputType: Int,
              format: Format,
              effects: List<Effect>,
            ) {
              registered.complete(Unit)
            }

            override fun onError(exception: VideoFrameProcessingException) {
              registered.completeExceptionally(exception)
              drawn.completeExceptionally(exception)
            }

            override fun onEnded() {
              drawn.completeExceptionally(VideoFrameProcessingException(NO_FRAME))
            }
          },
        )

    try {
      processor.registerInputStream(
        VideoFrameProcessor.INPUT_TYPE_BITMAP,
        source.inputFormat(),
        effects,
        at.inWholeMicroseconds,
      )
      registered.await()

      if (!processor.queueInputBitmap(source, ConstantRateTimestampIterator(ONE_FRAME_US, ONE_FRAME_RATE))) {
        throw VideoFrameProcessingException(REFUSED)
      }
      processor.signalEndOfInput()
      return drawn.await()
    } finally {
      withContext(NonCancellable + Dispatchers.Default) {
        processor.release()
        source.recycle()
      }
    }
  }

  private companion object {
    const val TEXTURE_CAPACITY = 1

    const val RENDER_AUTOMATICALLY = true

    const val ONE_FRAME_US = 1L
    const val ONE_FRAME_RATE = 1f

    const val NO_FRAME = "The effect chain ended without drawing the photo."
    const val REFUSED = "The effect chain refused the photo before it could be drawn."
    const val NO_PICTURE = "The image clip names no picture to read."
    const val NO_COPY = "The photo could not be copied into the effect chain."

    const val CHANNELS = 4

    val DIRECT = Executor { command -> command.run() }

    fun DataSourceBitmapLoader.load(item: MediaItem): ListenableFuture<Bitmap> = loadBitmap(item.pictureUri())

    fun MediaItem.pictureUri(): Uri = checkNotNull(localConfiguration) { NO_PICTURE }.uri

    fun Bitmap.inputFormat(): Format =
      Format
        .Builder()
        .setWidth(width)
        .setHeight(height)
        .setSampleMimeType(MimeTypes.IMAGE_RAW)
        .setColorInfo(ColorInfo.SRGB_BT709_FULL)
        .build()

    fun GlTextureInfo.readPixels(): Bitmap {
      val rowBytes = width * CHANNELS
      val pixels = ByteBuffer.allocateDirect(rowBytes * height)
      GlUtil.focusFramebufferUsingCurrentContext(fboId, width, height)
      GlUtil.checkGlError()
      GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
      GlUtil.checkGlError()

      val upright = ByteBuffer.allocateDirect(rowBytes * height)
      val row = ByteArray(rowBytes)
      for (y in height - 1 downTo 0) {
        pixels.position(y * rowBytes)
        pixels.get(row)
        upright.put(row)
      }
      upright.rewind()

      return Bitmap
        .createBitmap(width, height, Bitmap.Config.ARGB_8888)
        .also { it.copyPixelsFromBuffer(upright) }
    }

    suspend fun ListenableFuture<Bitmap>.awaitBitmap(): Bitmap =
      suspendCancellableCoroutine { continuation ->
        addListener(
          {
            try {
              continuation.resume(get()) { _, decoded, _ -> decoded.recycle() }
            } catch (
              @Suppress("TooGenericExceptionCaught") broken: Exception,
            ) {
              continuation.resumeWithException(broken)
            }
          },
          DIRECT,
        )
      }

    fun decodeOptions(): BitmapFactory.Options =
      BitmapFactory.Options().apply { inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB) }
  }
}
