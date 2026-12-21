package dev.jordond.filmstrip.thumbnail

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.media.FrameResult

internal class SerialThumbnailRun(
  private val request: (ThumbnailRequest, ThumbnailCallback) -> Cancellable,
  private val requests: List<ThumbnailRequest>,
  private val callback: ThumbnailBatchCallback,
) : Cancellable {
  private var cancelled = false
  private var handle: Cancellable? = null
  private var next = 0
  private var pumping = false
  private var deliveredWhilePumping = false

  init {
    pump()
  }

  override fun cancel() {
    if (cancelled) return
    cancelled = true
    handle?.cancel()
    handle = null
  }

  private fun pump() {
    if (pumping) return
    pumping = true
    try {
      while (!cancelled && next < requests.size) {
        deliveredWhilePumping = false
        val index = next
        val previous = handle
        handle = request(requests[index], ThumbnailCallback { result -> deliver(index, result) })
        previous?.cancel()
        if (!deliveredWhilePumping) return
      }

      handle?.cancel()
      handle = null
    } finally {
      pumping = false
    }
  }

  private fun deliver(
    index: Int,
    result: FrameResult,
  ) {
    if (cancelled) {
      (result as? FrameResult.Success)?.image?.close()
      return
    }

    next = index + 1
    callback.onThumbnail(index, result)

    if (pumping) {
      deliveredWhilePumping = true
      return
    }
    pump()
  }
}
