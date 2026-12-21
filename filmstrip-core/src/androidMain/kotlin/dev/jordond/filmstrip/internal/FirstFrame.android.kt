package dev.jordond.filmstrip.internal

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import dev.jordond.filmstrip.media.hevcBaseLayer
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.time.Duration.Companion.seconds

internal enum class FirstSample { Decodes, Damaged, NoDecoder }

internal fun MediaExtractor.firstSampleOf(
  track: Int,
  video: MediaFormat,
): FirstSample {
  val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
  val mime = video.getString(MediaFormat.KEY_MIME)
  if (codecs.codecInfos.none { info -> !info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } }) {
    return FirstSample.NoDecoder
  }
  val name = codecs.findDecoderForFormat(video) ?: return FirstSample.Decodes
  var codec: MediaCodec? = null
  var queued = false
  return try {
    val hevc = mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)
    val format = if (hevc) baseLayerFormat(track) else video
    selectTrack(track)
    seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
    codec = MediaCodec.createByCodecName(name)
    codec.configure(format, null, null, 0)
    codec.start()
    val deadline = System.nanoTime() + DECODER_HANG_BOUND.inWholeNanoseconds

    val sample = codec.dequeueInputBuffer(deadline.microsecondsLeft())
    val buffer = (if (sample >= 0) codec.getInputBuffer(sample) else null) ?: return FirstSample.Decodes
    val read = readSampleData(buffer, 0).coerceAtLeast(0)
    val size = if (hevc) buffer.keepBaseLayer(read) else read
    codec.queueInputBuffer(sample, 0, size, sampleTime.coerceAtLeast(0), 0)
    queued = true

    val end = codec.dequeueInputBuffer(deadline.microsecondsLeft())
    if (end < 0) return FirstSample.Decodes
    codec.queueInputBuffer(end, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)

    if (codec.endsWithoutPicture(deadline)) FirstSample.Damaged else FirstSample.Decodes
  } catch (failed: MediaCodec.CodecException) {
    if (queued) FirstSample.Damaged else FirstSample.Decodes
  } catch (unusable: IllegalStateException) {
    FirstSample.Decodes
  } catch (unopened: IOException) {
    FirstSample.Decodes
  } catch (refused: IllegalArgumentException) {
    FirstSample.Decodes
  } finally {
    codec?.release()
  }
}

private fun MediaExtractor.baseLayerFormat(track: Int): MediaFormat =
  getTrackFormat(track).also { format ->
    val sets = format.getByteBuffer(CODEC_SETS)?.bytes() ?: return@also
    val base = hevcBaseLayer(sets)
    if (base !== sets) format.setByteBuffer(CODEC_SETS, ByteBuffer.wrap(base))
  }

private fun ByteBuffer.keepBaseLayer(size: Int): Int {
  val sample = ByteArray(size).also { duplicate().apply { clear() }.get(it) }
  val base = hevcBaseLayer(sample)
  if (base !== sample) duplicate().apply { clear() }.put(base)
  return base.size
}

internal fun ByteBuffer.bytes(): ByteArray =
  duplicate().let { view ->
    ByteArray(view.remaining()).also {
      view.get(it)
    }
  }

private fun MediaCodec.endsWithoutPicture(deadline: Long): Boolean {
  val info = MediaCodec.BufferInfo()
  while (true) {
    val left = deadline.microsecondsLeft()
    if (left == 0L) return false
    val output = dequeueOutputBuffer(info, left)
    if (output < 0) continue
    releaseOutputBuffer(output, false)
    if (info.size > 0) return false
    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
  }
}

private fun Long.microsecondsLeft(): Long = ((this - System.nanoTime()) / 1_000).coerceAtLeast(0)

internal const val CODEC_SETS = "csd-0"

private val DECODER_HANG_BOUND = 5.seconds
