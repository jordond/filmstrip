package dev.jordond.filmstrip.media3.internal.bounds

import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors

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
