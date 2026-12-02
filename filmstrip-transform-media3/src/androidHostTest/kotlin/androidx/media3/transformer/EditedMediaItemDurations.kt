package androidx.media3.transformer

internal fun EditedMediaItem.durationAfterEffectsUs(renderedDurationUs: Long): Long =
  getDurationAfterEffectsApplied(renderedDurationUs)
