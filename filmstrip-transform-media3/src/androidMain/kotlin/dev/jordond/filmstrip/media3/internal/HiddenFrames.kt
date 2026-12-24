package dev.jordond.filmstrip.media3.internal

import dev.jordond.filmstrip.media3.internal.preview.HELD_WITHOUT_REFERENCE
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.Volatile

internal class HiddenFrames {
  @Volatile
  private var rangeUs: LongRange = LongRange.EMPTY

  @Volatile
  private var onKept: (() -> Unit)? = null

  @Volatile
  var playing: Boolean = false

  private val waiting = ConcurrentHashMap<Any, List<LongRange>>()

  fun hide(
    rangeUs: LongRange,
    onKept: (() -> Unit)? = null,
  ) {
    this.onKept = onKept
    this.rangeUs = rangeUs
  }

  fun hides(presentationTimeUs: Long): Boolean = presentationTimeUs in rangeUs

  fun wait(
    head: Any,
    rangeUs: LongRange,
  ) {
    waiting[head] =
      waiting[head]
        .orEmpty()
        .filterNot { it == rangeUs }
        .plusElement(rangeUs)
        .takeLast(HELD_WITHOUT_REFERENCE)
  }

  fun show(
    head: Any,
    presentationTimeUs: Long,
  ) {
    val standing = waiting[head] ?: return
    waiting[head] = standing.filterNot { presentationTimeUs in it }
  }

  fun forget(head: Any) {
    waiting.remove(head)
  }

  fun waits(presentationTimeUs: Long): Boolean =
    waiting.values.any { ranges -> ranges.any { presentationTimeUs in it } }

  fun kept() {
    val action = onKept ?: return
    onKept = null
    action()
  }
}
