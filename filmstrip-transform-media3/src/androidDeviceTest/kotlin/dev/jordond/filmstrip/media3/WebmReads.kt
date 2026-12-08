package dev.jordond.filmstrip.media3

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File
import java.nio.ByteBuffer

internal fun containerMimeOf(file: File): String? {
  val retriever = MediaMetadataRetriever()
  return try {
    retriever.setDataSource(file.path)
    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
  } finally {
    retriever.release()
  }
}

internal fun trackMimesOf(file: File): List<String> =
  extracted(file) { extractor ->
    (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
  }

internal fun opusPreSkipOf(file: File): Int =
  extracted(file) { extractor ->
    val format =
      (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }.first {
        it.getString(MediaFormat.KEY_MIME) == "audio/opus"
      }
    val head = format.getByteBuffer("csd-0")!!.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
    head.getShort(OPUS_PRE_SKIP_AT).toInt() and 0xFFFF
  }

internal class TrackPackets(
  val packets: List<ByteArray>,
  val timesUs: List<Long>,
  val syncs: List<Boolean>,
)

internal fun packetsOf(
  file: File,
  kind: String,
): TrackPackets =
  extracted(file) { extractor ->
    val track =
      (0 until extractor.trackCount).first {
        extractor
          .getTrackFormat(it)
          .getString(MediaFormat.KEY_MIME)
          .orEmpty()
          .startsWith(kind)
      }
    extractor.selectTrack(track)
    val packets = mutableListOf<ByteArray>()
    val times = mutableListOf<Long>()
    val syncs = mutableListOf<Boolean>()
    val buffer = ByteBuffer.allocate(PACKET_BUFFER)
    while (true) {
      val size = extractor.readSampleData(buffer, 0)
      if (size < 0) break
      buffer.rewind()
      packets += ByteArray(size).also { bytes -> buffer.get(bytes, 0, size) }
      times += extractor.sampleTime
      syncs += (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
      extractor.advance()
    }
    TrackPackets(packets, times, syncs)
  }

internal fun syncGapsOf(packets: TrackPackets): List<Int> {
  val keys = packets.syncs.indices.filter { packets.syncs[it] }
  return keys.zipWithNext { a, b -> b - a }.ifEmpty { listOf(packets.syncs.size) }
}

private inline fun <T> extracted(
  file: File,
  block: (MediaExtractor) -> T,
): T {
  val extractor = MediaExtractor()
  return try {
    extractor.setDataSource(file.path)
    block(extractor)
  } finally {
    extractor.release()
  }
}

private const val OPUS_PRE_SKIP_AT = 10
private const val PACKET_BUFFER = 8 * 1024 * 1024

internal fun webmCodecPrivateOf(file: File): ByteArray? {
  val bytes = file.readBytes()
  val clusterAt = indexOfId(bytes, CLUSTER_ID, 0).takeIf { it >= 0 } ?: bytes.size
  val at = indexOfId(bytes, CODEC_PRIVATE_ID, 0).takeIf { it in 0 until clusterAt } ?: return null
  var cursor = at + CODEC_PRIVATE_ID.size
  val first = bytes[cursor].toInt() and 0xFF
  val width = Integer.numberOfLeadingZeros(first) - Int.SIZE_BITS + Byte.SIZE_BITS + 1
  var size = (first and (0xFF shr width)).toLong()
  cursor += 1
  repeat(width - 1) { size = (size shl Byte.SIZE_BITS) or (bytes[cursor++].toLong() and 0xFF) }
  return bytes.copyOfRange(cursor, cursor + size.toInt())
}

private fun indexOfId(
  bytes: ByteArray,
  id: ByteArray,
  from: Int,
): Int = (from..bytes.size - id.size).firstOrNull { index -> id.indices.all { bytes[index + it] == id[it] } } ?: -1

private val CODEC_PRIVATE_ID = byteArrayOf(0x63, 0xA2.toByte())
private val CLUSTER_ID = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75)
