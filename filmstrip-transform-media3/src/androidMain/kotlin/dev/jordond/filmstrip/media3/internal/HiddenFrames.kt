package dev.jordond.filmstrip.media3.internal

import kotlin.concurrent.Volatile

internal class HiddenFrames {
  @Volatile
  private var rangeUs: LongRange = LongRange.EMPTY

  fun hide(rangeUs: LongRange) {
    this.rangeUs = rangeUs
  }

  fun hides(presentationTimeUs: Long): Boolean = presentationTimeUs in rangeUs
}
