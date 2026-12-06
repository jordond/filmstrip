package dev.jordond.filmstrip.media3.internal

import androidx.media3.transformer.EditedMediaItem

internal fun EditedMediaItem.audioDurationAfterEffectsUs(renderedDurationUs: Long): Long =
  effects.audioProcessors.fold(renderedDurationUs) { duration, processor ->
    processor.getDurationAfterProcessorApplied(duration)
  }
