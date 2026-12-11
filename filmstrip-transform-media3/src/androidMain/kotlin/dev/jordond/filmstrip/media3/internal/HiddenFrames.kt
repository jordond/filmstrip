package dev.jordond.filmstrip.media3.internal

import kotlin.concurrent.Volatile

internal class HiddenFrames {
  @Volatile
  private var rangeUs: LongRange = LongRange.EMPTY

  @Volatile
  private var onKept: (() -> Unit)? = null

  fun hide(
    rangeUs: LongRange,
    onKept: (() -> Unit)? = null,
  ) {
    this.onKept = onKept
    this.rangeUs = rangeUs
  }

  fun hides(presentationTimeUs: Long): Boolean = presentationTimeUs in rangeUs

  fun kept() {
    val action = onKept ?: return
    onKept = null
    action()
  }
}
