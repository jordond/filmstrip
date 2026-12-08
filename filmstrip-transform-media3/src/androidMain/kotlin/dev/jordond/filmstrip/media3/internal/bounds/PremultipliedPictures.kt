package dev.jordond.filmstrip.media3.internal.bounds

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.net.Uri
import android.os.Build
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.GlUtil
import androidx.media3.datasource.DataSourceBitmapLoader
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Executors

internal fun premultipliedPictures(context: Context): BitmapLoader =
  PremultipliedLoader(
    DataSourceBitmapLoader
      .Builder(context)
      .setExecutorService(MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor()))
      .setBitmapFactoryOptions(straightDecodeOptions())
      .setMaximumOutputDimension(GlUtil.MAX_BITMAP_DECODING_SIZE)
      .build(),
  )

internal fun straightDecodeOptions(): BitmapFactory.Options =
  BitmapFactory.Options().apply {
    inPremultiplied = false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
  }

internal class PremultipliedLoader(
  private val loader: BitmapLoader,
) : BitmapLoader by loader {
  override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = premultiplied(loader.decodeBitmap(data))

  override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = premultiplied(loader.loadBitmap(uri))

  private fun premultiplied(decoded: ListenableFuture<Bitmap>): ListenableFuture<Bitmap> =
    Futures.transform(decoded, { it.premultiplied() }, MoreExecutors.directExecutor())
}

internal fun Bitmap.premultiplied(): Bitmap {
  if (!hasAlpha() || isPremultiplied || config != Bitmap.Config.ARGB_8888) return this
  val codes = IntArray(width * height)
  getPixels(codes, 0, width, 0, 0, width, height)
  return Bitmap.createBitmap(codes, width, height, Bitmap.Config.ARGB_8888)
}
