package dev.jordond.filmstrip.media.remux

import kotlinx.io.Buffer
import kotlinx.io.Source
import kotlinx.io.readByteArray

internal fun idBytes(id: Long): ByteArray {
  var length = 1
  while ((id shr (8 * length)) != 0L) length++
  return ByteArray(length) { (id shr (8 * (length - 1 - it))).toByte() }
}

internal fun vint(
  value: Long,
  minLength: Int = 1,
): ByteArray {
  var length = minLength
  while (value >= (1L shl (7 * length)) - 1) length++
  val marked = value or (1L shl (7 * length))
  return ByteArray(length) { (marked shr (8 * (length - 1 - it))).toByte() }
}

internal val UNKNOWN_VINT: ByteArray = byteArrayOf(0x01, -1, -1, -1, -1, -1, -1, -1)

internal fun joined(parts: Array<out ByteArray>): ByteArray {
  val out = Buffer()
  parts.forEach { out.write(it) }
  return out.readByteArray()
}

internal fun element(
  id: Long,
  vararg body: ByteArray,
): ByteArray {
  val joined = joined(body)
  return idBytes(id) + vint(joined.size.toLong()) + joined
}

internal fun unknownSized(
  id: Long,
  vararg body: ByteArray,
): ByteArray = idBytes(id) + UNKNOWN_VINT + joined(body)

internal fun uintElement(
  id: Long,
  value: Long,
): ByteArray {
  var length = 1
  while (length < 8 && (value shr (8 * length)) != 0L) length++
  return element(id, ByteArray(length) { (value shr (8 * (length - 1 - it))).toByte() })
}

internal fun stringElement(
  id: Long,
  value: String,
): ByteArray = element(id, value.encodeToByteArray())

internal fun mkvFile(
  docType: String = "matroska",
  segmentChildren: List<ByteArray>,
  unknownSegment: Boolean = false,
): ByteArray {
  val header = element(0x1A45DFA3L, stringElement(0x4282L, docType))
  val segment =
    if (unknownSegment) {
      unknownSized(0x18538067L, *segmentChildren.toTypedArray())
    } else {
      element(0x18538067L, *segmentChildren.toTypedArray())
    }
  return header + segment
}

internal fun infoElement(timestampScale: Long? = null): ByteArray =
  element(0x1549A966L, *listOfNotNull(timestampScale?.let { uintElement(0x2AD7B1L, it) }).toTypedArray())

internal fun videoEntry(
  number: Long = 1,
  codec: String = "V_MPEG4/ISO/AVC",
  extra: List<ByteArray> = emptyList(),
  video: List<ByteArray> = listOf(uintElement(0xB0L, 320), uintElement(0xBAL, 240)),
): ByteArray =
  element(
    0xAEL,
    uintElement(0xD7L, number),
    uintElement(0x83L, 1),
    stringElement(0x86L, codec),
    element(0xE0L, *video.toTypedArray()),
    *extra.toTypedArray(),
  )

internal fun audioEntry(
  number: Long = 2,
  codec: String = "A_AAC",
  extra: List<ByteArray> = emptyList(),
): ByteArray =
  element(
    0xAEL,
    uintElement(0xD7L, number),
    uintElement(0x83L, 2),
    stringElement(0x86L, codec),
    element(0xE1L, uintElement(0x9FL, 2)),
    *extra.toTypedArray(),
  )

internal fun tracksElement(vararg entries: ByteArray): ByteArray = element(0x1654AE6BL, *entries)

internal fun clusterElement(
  timestamp: Long,
  vararg children: ByteArray,
): ByteArray = element(0x1F43B675L, uintElement(0xE7L, timestamp), *children)

internal fun unknownCluster(
  timestamp: Long,
  vararg children: ByteArray,
): ByteArray = unknownSized(0x1F43B675L, uintElement(0xE7L, timestamp), *children)

internal fun blockBody(
  track: Long,
  relative: Int,
  flags: Int,
  vararg after: ByteArray,
): ByteArray =
  vint(track) + byteArrayOf((relative shr 8).toByte(), relative.toByte(), flags.toByte()) +
    joined(after)

internal fun simpleBlock(
  track: Long,
  relative: Int,
  data: ByteArray,
  key: Boolean = true,
): ByteArray = element(0xA3L, blockBody(track, relative, if (key) 0x80 else 0, data))

internal fun sourceOf(bytes: ByteArray): Source = Buffer().also { it.write(bytes) }

internal class CollectedRemux(
  val withPayloads: Boolean,
  val keep: Boolean = true,
  val onPacket: suspend (Int) -> Unit = {},
) : RemuxSink {
  var tracks: List<RemuxTrack> = emptyList()
  var count = 0
  val packets = ArrayList<RemuxPacket>()
  val payloads = ArrayList<ByteArray?>()

  override suspend fun tracks(tracks: List<RemuxTrack>) {
    this.tracks = tracks
  }

  override suspend fun packet(
    packet: RemuxPacket,
    payload: Source?,
  ) {
    count++
    if (keep) {
      packets += packet
      payloads += payload?.readByteArray()
    }
    onPacket(count)
  }
}

internal suspend fun demuxed(
  bytes: ByteArray,
  withPayloads: Boolean = false,
  keep: Boolean = true,
  onPacket: suspend (Int) -> Unit = {},
): CollectedRemux =
  CollectedRemux(withPayloads, keep, onPacket).also {
    demuxMatroska(sourceOf(bytes), it, withPayloads)
  }
