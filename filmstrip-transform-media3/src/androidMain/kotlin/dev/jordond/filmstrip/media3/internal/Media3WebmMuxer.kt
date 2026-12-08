package dev.jordond.filmstrip.media3.internal

import android.os.ParcelFileDescriptor
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.muxer.Muxer
import androidx.media3.muxer.MuxerException
import androidx.media3.muxer.SeekableMuxerOutput
import androidx.media3.muxer.WebmMuxer
import com.google.common.collect.ImmutableList
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import kotlin.time.Duration.Companion.microseconds

internal fun media3WebmTrackEndOf(times: List<Long>): Long? {
  val shown = times.sortedDescending()
  val last = shown.firstOrNull() ?: return null
  val gap = shown.getOrNull(1)?.let { last - it } ?: return null
  return last + gap
}

internal fun media3WebmEndReport(
  plannedEnd: Long?,
  times: List<Long>,
): Adjustment? {
  val written = media3WebmTrackEndOf(times) ?: return null
  val shortBy = (plannedEnd ?: return null) - written
  if (shortBy <= 0) return null
  return Adjustment(
    kind = AdjustmentKind.EndShortened,
    requested = "video to ${plannedEnd.microseconds}",
    resolved = "video to ${written.microseconds}",
    message =
      "media3's WebmMuxer ends a track one sample gap after its last sample, so the copied video ends " +
        "${shortBy.microseconds} before the plan does. The last frame stays on screen while the audio plays on.",
  )
}

internal class Media3WebmMuxerFactory : Muxer.Factory {
  override fun create(path: String): Muxer = Media3WebmMuxer(WebmMuxer.Builder(SeekableMuxerOutput.of(path)).build())

  override fun create(pfd: ParcelFileDescriptor): Muxer =
    Media3WebmMuxer(WebmMuxer.Builder(SeekableMuxerOutput.of(pfd)).build())

  override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> =
    when (trackType) {
      C.TRACK_TYPE_VIDEO -> ImmutableList.of(MimeTypes.VIDEO_VP8, MimeTypes.VIDEO_VP9)
      C.TRACK_TYPE_AUDIO -> ImmutableList.of(MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_VORBIS)
      else -> ImmutableList.of()
    }

  override fun supportsWritingNegativeTimestampsInEditList(): Boolean = false
}

private class Media3WebmMuxer(
  private val muxer: Muxer,
) : Muxer by muxer {
  override fun addTrack(format: Format): Int {
    if (MimeTypes.isVideo(format.sampleMimeType) && format.rotationDegrees != 0) {
      throw MuxerException(
        "media3's WebmMuxer stores no rotation, so a turned video track has to be drawn upright first.",
        IllegalArgumentException("rotationDegrees ${format.rotationDegrees}"),
      )
    }
    return muxer.addTrack(format)
  }
}
