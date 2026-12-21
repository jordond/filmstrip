package dev.jordond.filmstrip.media3.internal

import android.os.ParcelFileDescriptor
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Muxer
import androidx.media3.transformer.InAppMp4Muxer
import com.google.common.collect.ImmutableList
import dev.jordond.filmstrip.export.Adjustment
import java.nio.ByteBuffer
import kotlin.time.Duration

internal const val COPY_AUDIO_SILENT: String =
  "The copy is shorter than one unit of the source's audio, so it holds no audio to write."

internal enum class CopyEnd {
  Mp4,
  Webm,
}

internal class CopyEndMuxerFactory(
  sourceEnd: Duration?,
  gridEnd: Duration?,
  private val end: CopyEnd = CopyEnd.Mp4,
  private val media3: Muxer.Factory = muxerFactoryOf(end, sourceEnd),
) : Muxer.Factory {
  private val plannedEnd: Long? = sourceEnd?.inWholeMicroseconds ?: gridEnd?.inWholeMicroseconds
  private val gridEnd = gridEnd?.inWholeMicroseconds.takeIf { sourceEnd == null }

  @Volatile
  var webmEnd: Adjustment? = null
    private set

  /**
   * Whether the copy held an audio track with nothing to hear in it, which was left out of the file.
   */
  @Volatile
  var leftAudioOut: Boolean = false
    private set

  override fun create(path: String): Muxer = CopyEndMuxer(media3.create(path))

  override fun create(pfd: ParcelFileDescriptor): Muxer = CopyEndMuxer(media3.create(pfd))

  override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> =
    media3.getSupportedSampleMimeTypes(trackType)

  override fun supportsWritingNegativeTimestampsInEditList(): Boolean =
    media3.supportsWritingNegativeTimestampsInEditList()

  private inner class CopyEndMuxer(
    private val muxer: Muxer,
  ) : Muxer {
    private var video: Int? = null
    private var audio: Int? = null
    private var audioUnit: Long? = null
    private val videoTimes = LatestTimes()
    private val audioTimes = LatestTimes()

    private val priming = mutableListOf<Pair<ByteBuffer, BufferInfo>>()
    private var heard = false
    private var closed = false

    override fun addTrack(format: Format): Int {
      val track = muxer.addTrack(format)
      if (MimeTypes.isVideo(format.sampleMimeType)) video = track
      if (MimeTypes.isAudio(format.sampleMimeType)) {
        audio = track
        audioUnit = fixedAudioUnitOf(format.sampleMimeType, format.sampleRate)
      }
      return track
    }

    override fun writeSampleData(
      trackId: Int,
      byteBuffer: ByteBuffer,
      bufferInfo: BufferInfo,
    ) {
      check(!closed) { "CopyEndMuxer is closed." }
      when (trackId) {
        video -> {
          videoTimes.add(bufferInfo.presentationTimeUs)
        }
        audio -> {
          audioTimes.add(bufferInfo.presentationTimeUs)
          if (end == CopyEnd.Mp4 && !heard && bufferInfo.presentationTimeUs < 0) {
            priming += byteBuffer.copied() to bufferInfo
            return
          }
          heard = true
          priming.forEach { (bytes, info) -> muxer.writeSampleData(trackId, bytes, info) }
          priming.clear()
        }
      }
      muxer.writeSampleData(trackId, byteBuffer, bufferInfo)
    }

    override fun addMetadataEntry(metadataEntry: Metadata.Entry) = muxer.addMetadataEntry(metadataEntry)

    override fun close() {
      if (closed) return
      closed = true
      try {
        if (end == CopyEnd.Webm) webmEnd = media3WebmEndReport(plannedEnd, videoTimes.toList())
        if (end == CopyEnd.Mp4) {
          video?.let { track ->
            gridEnd?.let { copiedVideoEndOf(videoTimes.toList(), it) }?.let { endTrack(track, it) }
          }
        }
        audio?.let { track ->
          when (val audioEnd = copiedAudioEndOf(audioTimes.toList(), audioUnit)) {
            is CopiedAudioEnd.At -> if (end == CopyEnd.Mp4) endTrack(track, audioEnd.time)
            CopiedAudioEnd.Silent -> leftAudioOut = true
            CopiedAudioEnd.Unstamped -> Unit
          }
        }
      } finally {
        muxer.close()
      }
    }

    private fun endTrack(
      track: Int,
      time: Long,
    ) = muxer.writeSampleData(track, ByteBuffer.allocateDirect(0), BufferInfo(time, 0, C.BUFFER_FLAG_END_OF_STREAM))

    private fun ByteBuffer.copied(): ByteBuffer =
      ByteBuffer.allocateDirect(remaining()).also {
        it.put(duplicate())
        it.flip()
      }
  }
}

private fun muxerFactoryOf(
  end: CopyEnd,
  sourceEnd: Duration?,
): Muxer.Factory =
  when (end) {
    CopyEnd.Mp4 -> InAppMp4Muxer.Factory().apply { sourceEnd?.let { setVideoDurationUs(it.inWholeMicroseconds) } }
    CopyEnd.Webm -> Media3WebmMuxerFactory()
  }
