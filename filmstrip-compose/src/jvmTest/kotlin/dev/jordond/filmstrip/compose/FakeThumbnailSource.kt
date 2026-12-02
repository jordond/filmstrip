package dev.jordond.filmstrip.compose

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.thumbnail.ThumbnailCallback
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import java.awt.image.BufferedImage
import kotlin.time.Duration

internal class FakeThumbnailSource : ThumbnailSource {
  private var pending: Pending? = null

  val requests: MutableList<ThumbnailRequest> = mutableListOf()
  val requested: MutableList<Duration> = mutableListOf()
  val cancelled: MutableList<Duration> = mutableListOf()
  val images: MutableList<PlatformImage> = mutableListOf()

  var autoDeliver: Boolean = true
  var failing: Boolean = false

  override fun requestThumbnail(
    request: ThumbnailRequest,
    callback: ThumbnailCallback,
  ): Cancellable {
    requests += request
    requested += request.position
    val entry = Pending(request.position, callback)
    pending = entry
    if (autoDeliver) deliver()

    return Cancellable {
      if (entry.settled) return@Cancellable
      entry.settled = true
      cancelled += entry.position
      if (pending === entry) pending = null
    }
  }

  fun deliver() {
    val entry = pending ?: return
    if (entry.settled) return
    entry.settled = true
    pending = null

    if (failing) {
      entry.callback.onThumbnail(FrameResult.Failure(UNREADABLE))
      return
    }

    val image = PlatformImage(BufferedImage(FRAME_WIDTH, FRAME_HEIGHT, BufferedImage.TYPE_INT_ARGB))
    images += image
    entry.callback.onThumbnail(FrameResult.Success(image, entry.position))
  }

  private class Pending(
    val position: Duration,
    val callback: ThumbnailCallback,
  ) {
    var settled: Boolean = false
  }

  companion object {
    const val FRAME_WIDTH: Int = 16
    const val FRAME_HEIGHT: Int = 9

    const val FRAME_BYTES: Long = FRAME_WIDTH.toLong() * FRAME_HEIGHT * BYTES_PER_PIXEL

    val UNREADABLE = FilmstripError.SourceUnreadable("fake", "no decoder under this source")
  }
}

internal fun filmstripWith(source: FakeThumbnailSource): Filmstrip =
  Filmstrip { autoRegister(false).addThumbnailSourceFactory { _, _ -> source } }

internal val PlatformImage.isClosed: Boolean get() = widthPx == 0
