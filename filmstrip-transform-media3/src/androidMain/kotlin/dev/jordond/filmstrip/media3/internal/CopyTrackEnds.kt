package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.MimeTypes
import dev.jordond.filmstrip.media3.internal.encoder.aacBlockFrames

private const val MICROS_PER_SECOND = 1_000_000L

internal fun copiedVideoEndOf(
  written: List<Long>,
  gridEnd: Long,
): Long? {
  val last = written.maxOrNull() ?: return null
  return gridEnd.takeIf { last < it }
}

internal sealed interface CopiedAudioEnd {
  data class At(
    val time: Long,
  ) : CopiedAudioEnd

  data object Silent : CopiedAudioEnd

  data object Unstamped : CopiedAudioEnd
}

internal fun copiedAudioEndOf(
  written: List<Long>,
  loneUnit: Long?,
): CopiedAudioEnd {
  val shown = written.sortedDescending()
  val last = shown.firstOrNull()?.takeIf { it >= 0 } ?: return CopiedAudioEnd.Silent
  val unit = shown.getOrNull(1)?.let { last - it } ?: loneUnit ?: return CopiedAudioEnd.Unstamped
  return CopiedAudioEnd.At(last + unit)
}

internal fun fixedAudioUnitOf(
  mimeType: String?,
  sampleRate: Int,
): Long? =
  if (mimeType == MimeTypes.AUDIO_AAC && sampleRate > 0) {
    aacBlockFrames(sampleRate) * MICROS_PER_SECOND / sampleRate
  } else {
    null
  }
