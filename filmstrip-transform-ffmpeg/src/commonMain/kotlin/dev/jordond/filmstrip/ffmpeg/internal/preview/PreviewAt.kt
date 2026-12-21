package dev.jordond.filmstrip.ffmpeg.internal.preview

import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

internal class PreviewAt(
  val at: Duration,
) : AbstractCoroutineContextElement(PreviewAt) {
  companion object Key : CoroutineContext.Key<PreviewAt>
}

internal suspend fun previewAtOfLowering(): Duration = currentCoroutineContext()[PreviewAt]?.at ?: Duration.ZERO
