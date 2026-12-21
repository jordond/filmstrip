package dev.jordond.filmstrip.media.remux

import dev.jordond.filmstrip.InternalFilmstripApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.io.Buffer
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.readByteArray

private const val MDAT_SMALL_HEADER: Int = 8

private const val MDAT_LARGE_HEADER: Int = 16

private const val MAX_U32: Long = 0xFFFFFFFFL

private val FTYP: ByteArray =
  boxOf("ftyp") {
    write("isom".encodeToByteArray())
    writeInt(512)
    write("isomiso2mp41".encodeToByteArray())
  }

internal class Mp4Layout(
  val head: ByteArray,
  val payloadBytes: Long,
  val isWide: Boolean,
  val isLarge: Boolean,
)

internal fun layoutOf(tables: SampleTables): Mp4Layout {
  val written = tables.tracks.indices.filter { tables.samples[it].pts.size > 0 }
  if (written.isEmpty()) malformedRemux("a file with no samples")
  val timings = written.map { TrackTiming(tables.tracks[it], tables.samples[it]) }
  val scale = timings[0].track.timescale
  if (timings.any { it.track.timescale != scale }) malformedRemux("tracks on different clocks")
  val ordered =
    timings.filter { it.track.kind == RemuxKind.Audio } + timings.filter { it.track.kind == RemuxKind.Video }
  val origin = timings.minOf { it.start }
  val payload = tables.payloadBytes
  val isLarge = payload + MDAT_SMALL_HEADER > MAX_U32
  val header = if (isLarge) MDAT_LARGE_HEADER else MDAT_SMALL_HEADER
  var wide = false
  var start = FTYP.size + moovOf(ordered, origin, scale, false, 0).size + header.toLong()
  if (start + payload > MAX_U32) {
    wide = true
    start = FTYP.size + moovOf(ordered, origin, scale, true, 0).size + header.toLong()
  }
  val moov = moovOf(ordered, origin, scale, wide, start)
  val head = Buffer()
  head.write(FTYP)
  head.write(moov)
  if (isLarge) {
    head.writeInt(1)
    head.write("mdat".encodeToByteArray())
    head.writeLong(payload + header)
  } else {
    head.writeInt((payload + header).toInt())
    head.write("mdat".encodeToByteArray())
  }
  return Mp4Layout(head.readByteArray(), payload, wide, isLarge)
}

private fun moovOf(
  timings: List<TrackTiming>,
  origin: Long,
  scale: Long,
  wide: Boolean,
  dataStart: Long,
): ByteArray {
  val spans = timings.map { (it.start - origin) + it.editLength }
  return boxOf("moov") {
    fullBox("mvhd", 1, 0) {
      writeLong(0)
      writeLong(0)
      writeInt(scale.toInt())
      writeLong(spans.max())
      writeInt(0x00010000)
      writeShort(0x0100)
      zeros(10)
      matrix()
      zeros(24)
      writeInt(timings.size + 1)
    }
    timings.forEachIndexed { index, timing ->
      write(trakOf(timing, index + 1, timing.start - origin, wide, dataStart))
    }
  }
}

private fun Buffer.matrix(rollDegrees: Int = 0) {
  val (cos, sin) =
    when (rollDegrees) {
      90 -> 0 to 1
      180 -> -1 to 0
      270 -> 0 to -1
      else -> 1 to 0
    }
  writeInt(cos shl 16)
  writeInt(-sin shl 16)
  writeInt(0)
  writeInt(sin shl 16)
  writeInt(cos shl 16)
  writeInt(0)
  writeInt(0)
  writeInt(0)
  writeInt(0x40000000)
}

private fun rollOf(video: RemuxVideo?): Int {
  val roll = video?.rollDegrees ?: return 0
  val turns = ((roll % 360 + 360) % 360)
  val rounded = kotlin.math.round(turns)
  if (kotlin.math.abs(turns - rounded) > ROLL_TOLERANCE || rounded.toInt() % 90 != 0) {
    refuseRemux("Apple's remux keeps a roll of 0, 90, 180 or 270 degrees only")
  }
  return rounded.toInt() % 360
}

private const val ROLL_TOLERANCE: Double = 0.001

private fun trakOf(
  timing: TrackTiming,
  id: Int,
  gap: Long,
  wide: Boolean,
  dataStart: Long,
): ByteArray {
  val track = timing.track
  val isVideo = track.kind == RemuxKind.Video
  val enabled = isVideo || track.isDefault
  return boxOf("trak") {
    fullBox("tkhd", 1, if (enabled) 7 else 6) {
      writeLong(0)
      writeLong(0)
      writeInt(id)
      writeInt(0)
      writeLong(gap + timing.editLength)
      zeros(8)
      writeShort(0)
      writeShort(0)
      writeShort(if (isVideo) 0 else 0x0100)
      writeShort(0)
      matrix(rollOf(track.video))
      val video = track.video
      writeInt(if (video == null) 0 else video.displayWidth shl 16)
      writeInt(if (video == null) 0 else video.displayHeight shl 16)
    }
    box("edts") {
      fullBox("elst", 1, 0) {
        writeInt(if (gap > 0) 2 else 1)
        if (gap > 0) {
          writeLong(gap)
          writeLong(-1)
          writeInt(0x00010000)
        }
        writeLong(timing.editLength)
        writeLong(timing.editStart)
        writeInt(0x00010000)
      }
    }
    box("mdia") {
      fullBox("mdhd", 1, 0) {
        writeLong(0)
        writeLong(0)
        writeInt(track.timescale.toInt())
        writeLong(timing.mediaDuration)
        writeShort(packedLanguage(track.language).toShort())
        writeShort(0)
      }
      fullBox("hdlr", 0, 0) {
        writeInt(0)
        write((if (isVideo) "vide" else "soun").encodeToByteArray())
        zeros(12)
        writeByte(0)
      }
      box("minf") {
        if (isVideo) {
          fullBox("vmhd", 0, 1) { zeros(8) }
        } else {
          fullBox("smhd", 0, 0) { zeros(4) }
        }
        box("dinf") {
          fullBox("dref", 0, 0) {
            writeInt(1)
            fullBox("url ", 0, 1) {}
          }
        }
        write(timing.sampleTable(wide, dataStart))
      }
    }
  }
}

private fun Buffer.write(buffer: Buffer) = write(buffer, buffer.size)

private fun packedLanguage(language: String?): Int {
  val code = language?.takeIf { it.length == 3 && it.all { c -> c in 'a'..'z' } } ?: "und"
  return code.fold(0) { packed, c -> (packed shl 5) or (c.code - 0x60) }
}

/**
 * Writes the MP4 file holding every audio and video track of the Matroska, WebM or transport stream that [open] reads.
 *
 * A Matroska or WebM source is read twice, once for the tables and once to stream each payload after the `moov` box. A
 * transport stream is read once more before those, to find its tracks. Audio tracks get ids from 1 in source order and
 * video tracks follow, and each track starts after an empty edit equal to its offset from the earliest track.
 *
 * @param open Opens the source from its start, and is called once for each pass.
 * @param sink Where the file is written.
 * @throws MalformedRemux when the source is damaged or holds something the remux refuses.
 */
@InternalFilmstripApi
public suspend fun remuxToMp4(
  open: () -> Source,
  sink: Sink,
) {
  val tables = tablesOf(open)
  val layout = layoutOf(tables)
  sink.write(layout.head)
  var at = 0L
  val seen = IntArray(tables.tracks.size)
  val payloads =
    object : RemuxSink {
      override suspend fun tracks(tracks: List<RemuxTrack>) {}

      override suspend fun packet(
        packet: RemuxPacket,
        payload: Source?,
      ) {
        currentCoroutineContext().ensureActive()
        val index = at.toInt()
        if (index >= tables.arrival.size || tables.arrival[index].toInt() != packet.track) {
          malformedRemux("the source changed between passes")
        }
        val expected = tables.samples[packet.track].sizes[seen[packet.track]++]
        if (expected != packet.size) malformedRemux("the source changed between passes")
        if (packet.prefix.isNotEmpty()) sink.write(packet.prefix)
        if (payload != null) sink.write(payload, packet.payloadSize)
        at++
      }
    }
  readSource(open, payloads, true, tables.tracks)
  if (at != tables.arrival.size.toLong()) malformedRemux("the source changed between passes")
  sink.flush()
}

private suspend fun tablesOf(open: () -> Source): SampleTables {
  var tables: SampleTables? = null
  val collect =
    object : RemuxSink {
      override suspend fun tracks(tracks: List<RemuxTrack>) {
        tables = SampleTables(tracks)
      }

      override suspend fun packet(
        packet: RemuxPacket,
        payload: Source?,
      ) {
        checkNotNull(tables).add(packet)
      }
    }
  readSource(open, collect, false, null)
  return checkNotNull(tables) { "no tracks" }
}

private suspend fun readSource(
  open: () -> Source,
  into: RemuxSink,
  withPayloads: Boolean,
  known: List<RemuxTrack>?,
) {
  val source = open()
  try {
    val isMatroska = source.request(4) && source.peek().readInt() == EBML_MAGIC
    when {
      isMatroska -> demuxMatroska(source, into, withPayloads)
      else -> demuxTransportStream(source, known ?: probed(open), into, withPayloads)
    }
  } finally {
    source.close()
  }
}

private suspend fun probed(open: () -> Source): List<RemuxTrack> {
  val source = open()
  try {
    return probeTransportStream(source)
  } finally {
    source.close()
  }
}

private const val EBML_MAGIC: Int = 0x1A45DFA3
