package dev.jordond.filmstrip.media3

import android.media.MediaExtractor
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.inspector.MediaExtractorCompat
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.SeekableMuxerOutput
import androidx.media3.muxer.WebmMuxer
import java.io.File
import java.nio.ByteBuffer

internal fun squarePixelWebmOf(
  source: File,
  target: File,
) {
  target.delete()
  val readers = mutableListOf<MediaExtractorCompat>()
  val muxer = WebmMuxer.Builder(SeekableMuxerOutput.of(target.path)).build()
  try {
    val probe = MediaExtractorCompat().also { readers += it }
    probe.setDataSource(Uri.fromFile(source), 0L)
    val tracks =
      (0 until probe.trackCount).map { index ->
        val format = probe.getTrackFormat(index)
        val reader = if (index == 0) probe else MediaExtractorCompat().also { readers += it }
        if (index != 0) reader.setDataSource(Uri.fromFile(source), 0L)
        reader.selectTrack(index)
        reader to
          muxer.addTrack(
            MediaFormatUtil
              .createFormatFromMediaFormat(format)
              .buildUpon()
              .setPixelWidthHeightRatio(1f)
              .build(),
          )
      }
    val buffer = ByteBuffer.allocate(SAMPLE_BUFFER_BYTES)
    while (true) {
      val next = tracks.filter { (reader, _) -> reader.sampleTime >= 0 }.minByOrNull { it.first.sampleTime } ?: break
      val (reader, track) = next
      buffer.clear()
      val size = reader.readSampleData(buffer, 0)
      buffer.limit(size)
      val sync = (reader.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
      muxer.writeSampleData(
        track,
        buffer,
        BufferInfo(reader.sampleTime, size, if (sync) C.BUFFER_FLAG_KEY_FRAME else 0),
      )
      reader.advance()
    }
  } finally {
    muxer.close()
    readers.forEach { it.release() }
  }
}

private const val SAMPLE_BUFFER_BYTES = 1 shl 20
