package dev.jordond.filmstrip.media.remux

import kotlinx.coroutines.ensureActive
import kotlinx.io.Buffer
import kotlinx.io.Source
import kotlinx.io.readByteArray
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

internal const val TS_TIMESCALE: Long = 90_000L

internal const val MAX_TS_SECTION: Int = 1021

internal const val MAX_ELEMENTARY_PIDS: Int = 64

internal const val MAX_PES_BYTES: Long = 64L shl 20

internal const val MAX_BUFFERED_PES_BYTES: Long = 96L shl 20

internal const val DTS_DELTA_THRESHOLD: Long = 10 * TS_TIMESCALE

private const val WRAP: Long = 1L shl 33
private const val HALF_WRAP: Long = 1L shl 32
private const val SYNC: Int = 0x47
private const val BYTES_PER_CANCEL_CHECK: Long = 1L shl 20

private class TsStream(
  val pid: Int,
  val type: Int,
  val language: String? = null,
) {
  val isVideo: Boolean get() = type == 0x1B || type == 0x24
}

private class TsPes(
  val randomAccess: Boolean,
  val pts: Long?,
  val dts: Long?,
  val data: ByteArray,
  val start: Int,
  val end: Int,
) {
  fun bytes(): ByteArray = data.copyOfRange(start, end)
}

private fun supported(type: Int): Boolean = type in setOf(0x1B, 0x24, 0x0F, 0x03, 0x04, 0x81, 0x87)

private class PesBuffer {
  val bytes = Buffer()
  var size = 0L
  var randomAccess = false
  var open = false
  var wrap = 0L
  var lastPts: Long? = null
}

private class Sections {
  private var data = ByteArray(0)
  private var open = false

  fun feed(
    payload: ByteArray,
    start: Int,
    end: Int,
    unitStart: Boolean,
  ): ByteArray? {
    var from = start
    if (unitStart) {
      val pointer = payload[from].toInt() and 0xFF
      from += 1 + pointer
      if (from > end) malformedRemux("section pointer past its packet")
      data = ByteArray(0)
      open = true
    }
    if (!open) return null
    data += payload.copyOfRange(from, end)
    if (data.size < 3) return null
    val length = ((data[1].toInt() and 0xF) shl 8) or (data[2].toInt() and 0xFF)
    if (length > MAX_TS_SECTION) malformedRemux("a section of $length bytes")
    if (data.size < 3 + length) return null
    open = false
    return data.copyOf(3 + length)
  }
}

private interface TsHandler {
  suspend fun streams(streams: List<TsStream>)

  suspend fun pes(
    stream: TsStream,
    pes: TsPes,
  ): Boolean
}

private suspend fun readTransportStream(
  source: Source,
  handler: TsHandler,
) {
  val packetSize = packetSizeOf(source)
  val offset = packetSize - 188
  val raw = ByteArray(packetSize)
  val patSections = Sections()
  val pmtSections = Sections()
  var pmtPid = -1
  val streams = HashMap<Int, TsStream>()
  val buffers = HashMap<Int, PesBuffer>()
  var announced = false
  var consumed = 0L
  var active = true
  var buffered = 0L

  suspend fun flush(
    stream: TsStream,
    buffer: PesBuffer,
  ) {
    if (!buffer.open) return
    buffer.open = false
    val data = buffer.bytes.readByteArray()
    buffered -= buffer.size
    buffer.size = 0
    if (data.size < 9) return
    val pes = pesOf(data, buffer)?.let { TsPes(buffer.randomAccess, it.pts, it.dts, data, it.start, it.end) } ?: return
    if (!handler.pes(stream, pes)) active = false
  }

  while (active && source.request(packetSize.toLong())) {
    var filled = 0
    while (filled < packetSize) filled += source.readAtMostTo(raw, filled, packetSize)
    consumed += packetSize
    if (consumed % BYTES_PER_CANCEL_CHECK < packetSize) coroutineContext.ensureActive()
    if ((raw[offset].toInt() and 0xFF) != SYNC) malformedRemux("transport stream lost sync")
    val b1 = raw[offset + 1].toInt() and 0xFF
    if ((b1 and 0x80) != 0) continue
    val pid = ((b1 and 0x1F) shl 8) or (raw[offset + 2].toInt() and 0xFF)
    val unitStart = (b1 and 0x40) != 0
    val control = (raw[offset + 3].toInt() shr 4) and 3
    var at = offset + 4
    val end = offset + 188
    var randomAccess = false
    if ((control and 2) != 0) {
      val length = raw[at].toInt() and 0xFF
      if (length > 0 && at + 1 < end) randomAccess = (raw[at + 1].toInt() and 0x40) != 0
      at += 1 + length
    }
    if ((control and 1) == 0 || at >= end) continue
    when {
      pid == 0 && pmtPid < 0 -> {
        patSections.feed(raw, at, end, unitStart)?.let { pmtPid = pmtPidOf(it) }
      }
      pid == pmtPid && !announced -> {
        pmtSections.feed(raw, at, end, unitStart)?.let { section ->
          val found = streamsOf(section)
          found.forEach { streams[it.pid] = it }
          announced = true
          handler.streams(found)
        }
      }
      else -> {
        val stream = streams[pid] ?: continue
        val buffer = buffers.getOrPut(pid) { PesBuffer() }
        if (unitStart) {
          flush(stream, buffer)
          if (!active) break
          buffer.open = true
          buffer.randomAccess = randomAccess
        }
        if (!buffer.open) continue
        buffer.bytes.write(raw, at, end)
        buffer.size += end - at
        buffered += end - at
        val limit = if (stream.isVideo) MAX_PES_BYTES else MAX_AUDIO_PES_BYTES
        if (buffer.size > limit) malformedRemux("a PES past $limit bytes")
        if (buffered >
          MAX_BUFFERED_PES_BYTES
        ) {
          malformedRemux("more than $MAX_BUFFERED_PES_BYTES bytes of PES open at once")
        }
      }
    }
  }
  if (active) {
    for (stream in streams.values.sortedBy { it.pid }) {
      val buffer = buffers[stream.pid] ?: continue
      flush(stream, buffer)
      if (!active) break
    }
  }
}

private fun packetSizeOf(source: Source): Int {
  val peek = source.peek()
  if (!peek.request(197)) malformedRemux("transport stream shorter than two packets")
  val head = peek.readByteArray(197)

  fun at(index: Int): Int = head[index].toInt() and 0xFF
  return when {
    at(0) == SYNC && at(188) == SYNC -> 188
    at(4) == SYNC && at(196) == SYNC -> 192
    else -> malformedRemux("not a transport stream")
  }
}

private fun pmtPidOf(section: ByteArray): Int {
  if (section[0].toInt() != 0) malformedRemux("a PAT with table id ${section[0]}")
  var at = 8
  val end = section.size - 4
  while (at + 4 <= end) {
    val program = ((section[at].toInt() and 0xFF) shl 8) or (section[at + 1].toInt() and 0xFF)
    val pid = ((section[at + 2].toInt() and 0x1F) shl 8) or (section[at + 3].toInt() and 0xFF)
    if (program != 0) return pid
    at += 4
  }
  malformedRemux("a PAT with no program")
}

private const val PMT_HEADER_BYTES = 16

private fun streamsOf(section: ByteArray): List<TsStream> {
  if (section[0].toInt() != 2) malformedRemux("a PMT with table id ${section[0]}")
  if (section.size < PMT_HEADER_BYTES) malformedRemux("a PMT of ${section.size} bytes")
  var at = 12 + (((section[10].toInt() and 0xF) shl 8) or (section[11].toInt() and 0xFF))
  val end = section.size - 4
  val found = ArrayList<TsStream>()
  var all = 0
  while (at + 5 <= end) {
    val type = section[at].toInt() and 0xFF
    val pid = ((section[at + 1].toInt() and 0x1F) shl 8) or (section[at + 2].toInt() and 0xFF)
    val info = ((section[at + 3].toInt() and 0xF) shl 8) or (section[at + 4].toInt() and 0xFF)
    if (++all > MAX_ELEMENTARY_PIDS) malformedRemux("more than $MAX_ELEMENTARY_PIDS elementary streams")
    if (supported(type)) found += TsStream(pid, type, languageOf(section, at + 5, minOf(at + 5 + info, end)))
    at += 5 + info
  }
  return found
}

private fun languageOf(
  section: ByteArray,
  from: Int,
  end: Int,
): String? {
  var at = from
  while (at + 2 <= end) {
    val length = section[at + 1].toInt() and 0xFF
    if (section[at].toInt() == 0x0A && length >= 4 && at + 5 <= end) {
      val code = section.copyOfRange(at + 2, at + 5).decodeToString()
      return code.takeIf { it.all { c -> c in 'a'..'z' } && it != "und" }
    }
    at += 2 + length
  }
  return null
}

private fun timestampAt(
  data: ByteArray,
  at: Int,
): Long {
  fun b(i: Int): Long = (data[at + i].toLong() and 0xFF)
  return (((b(0) shr 1) and 7) shl 30) or (b(1) shl 22) or ((b(2) shr 1) shl 15) or (b(3) shl 7) or (b(4) shr 1)
}

private class PesHeader(
  val pts: Long?,
  val dts: Long?,
  val start: Int,
  val end: Int,
)

private fun pesOf(
  data: ByteArray,
  buffer: PesBuffer,
): PesHeader? {
  if (data[0].toInt() != 0 || data[1].toInt() != 0 || data[2].toInt() != 1) return null
  val flags = (data[7].toInt() and 0xFF) shr 6
  val header = data[8].toInt() and 0xFF
  val start = 9 + header
  if (start > data.size) return null
  var pts: Long? = null
  var dts: Long? = null
  if (flags >= 2 && header >= 5) pts = timestampAt(data, 9)
  if (flags == 3 && header >= 10) dts = timestampAt(data, 14)
  if (pts != null) {
    val last = buffer.lastPts
    if (last != null) {
      val delta = pts + buffer.wrap - last
      if (delta < -HALF_WRAP) {
        buffer.wrap += WRAP
      } else if (delta > HALF_WRAP) {
        buffer.wrap -= WRAP
      }
    }
    pts += buffer.wrap
    buffer.lastPts = pts
    if (dts != null) {
      dts += buffer.wrap
      if (dts > pts + HALF_WRAP) dts -= WRAP
    }
  }
  val declared = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
  val end = if (declared > 0 && 6 + declared <= data.size) 6 + declared else data.size
  if (end < start) malformedRemux("a PES of $declared bytes shorter than its header")
  return PesHeader(pts, dts, start, end)
}

private fun codecOf(type: Int): String =
  when (type) {
    0x1B -> "V_MPEG4/ISO/AVC"
    0x24 -> "V_MPEGH/ISO/HEVC"
    0x0F -> "A_AAC"
    0x03, 0x04 -> "A_MPEG/L3"
    0x81 -> "A_AC3"
    else -> "A_EAC3"
  }

private fun framesOf(
  stream: TsStream,
  data: ByteArray,
): AudioFrames? =
  when (stream.type) {
    0x0F -> adtsFrames(data)
    0x81 -> ac3Frames(data, false)
    0x87 -> ac3Frames(data, true)
    else -> mp3Frames(data)
  }

private fun trackOf(
  stream: TsStream,
  pes: TsPes,
): RemuxTrack? {
  val hevc = stream.type == 0x24
  if (stream.isVideo) {
    val unit = lengthPrefixed(pes.data, hevc, pes.start, pes.end)
    val spsType = if (hevc) 33 else 7
    val sets = unit.parameterSets
    val needed = if (hevc) listOf(32, 33, 34) else listOf(7, 8)
    val types = sets.map { if (hevc) (it[0].toInt() shr 1) and 0x3F else it[0].toInt() and 0x1F }
    if (!types.containsAll(needed)) return null
    val sps = sets[types.indexOf(spsType)]
    val size = (if (hevc) hevcSize(sps) else avcSize(sps)) ?: return null
    if (size.width !in 1..MAX_PICTURE_SIDE || size.height !in 1..MAX_PICTURE_SIDE) {
      malformedRemux("a ${size.width} x ${size.height} picture")
    }
    val unique = sets.filterIndexed { i, set -> sets.indexOfFirst { it.contentEquals(set) } == i }
    return RemuxTrack(
      stream.pid.toLong(),
      RemuxKind.Video,
      codecOf(stream.type),
      ByteArray(0),
      0,
      true,
      null,
      TS_TIMESCALE,
      null,
      RemuxVideo(size.width, size.height, size.width, size.height, null, null),
      null,
      ByteArray(0),
      unique,
    )
  }
  val frames = framesOf(stream, pes.bytes()) ?: return null
  return RemuxTrack(
    stream.pid.toLong(),
    RemuxKind.Audio,
    codecOf(stream.type),
    frames.config,
    0,
    false,
    stream.language,
    TS_TIMESCALE,
    null,
    null,
    RemuxAudio(frames.sampleRate.toDouble(), frames.channels, null),
    ByteArray(0),
  )
}

internal suspend fun probeTransportStream(source: Source): List<RemuxTrack> {
  val found = HashMap<Int, RemuxTrack>()
  var listed: List<TsStream> = emptyList()
  readTransportStream(
    source,
    object : TsHandler {
      override suspend fun streams(streams: List<TsStream>) {
        listed = streams
      }

      override suspend fun pes(
        stream: TsStream,
        pes: TsPes,
      ): Boolean {
        if (stream.pid !in found) trackOf(stream, pes)?.let { found[stream.pid] = it }
        return found.size < listed.size
      }
    },
  )
  return listed.mapNotNull { found[it.pid] }
}

internal suspend fun demuxTransportStream(
  source: Source,
  tracks: List<RemuxTrack>,
  into: RemuxSink,
  withPayloads: Boolean,
) {
  into.tracks(tracks)
  val index = tracks.indices.associateBy { tracks[it].number.toInt() }
  val timeline = Timeline(tracks.size)
  var samples = 0L
  readTransportStream(
    source,
    object : TsHandler {
      override suspend fun streams(streams: List<TsStream>) {}

      override suspend fun pes(
        stream: TsStream,
        pes: TsPes,
      ): Boolean {
        val track = index[stream.pid] ?: return true
        if (stream.isVideo) {
          val unit = lengthPrefixed(pes.data, stream.type == 0x24, pes.start, pes.end)
          if (unit.size == 0L) return true
          val pts = pes.pts ?: pes.dts ?: return true
          val dts = pes.dts ?: pts
          val shifted = timeline.place(track, dts, pts, null)
          emit(track, shifted.first, shifted.second, null, pes.randomAccess || unit.isKey, unit.size, unit.payload)
          if (++samples > MAX_SAMPLES) malformedRemux("more than $MAX_SAMPLES samples")
          return true
        }
        val body = pes.bytes()
        val audio = framesOf(stream, body) ?: return true
        var elapsed = 0L
        var played = 0L
        val rate = audio.sampleRate.toLong()
        val first = pes.pts ?: timeline.expected(track)
        for (frame in audio.frames) {
          val ticks = (played + frame.samples) * TS_TIMESCALE / rate - elapsed
          val start = first + elapsed
          val shifted = timeline.place(track, start, start, ticks)
          emit(
            track,
            shifted.first,
            shifted.second,
            ticks,
            true,
            frame.length.toLong(),
            if (withPayloads) Buffer().also { it.write(body, frame.offset, frame.offset + frame.length) } else null,
          )
          if (++samples > MAX_SAMPLES) malformedRemux("more than $MAX_SAMPLES samples")
          played += frame.samples
          elapsed = played * TS_TIMESCALE / rate
        }
        return true
      }

      private suspend fun emit(
        track: Int,
        dts: Long,
        pts: Long,
        duration: Long?,
        key: Boolean,
        size: Long,
        payload: Buffer?,
      ) {
        val packet = RemuxPacket(track, pts, duration, key, ByteArray(0), size, 0, dts)
        into.packet(packet, if (withPayloads) payload else null)
      }
    },
  )
}

private class Timeline(
  count: Int,
) {
  private var offset = 0L
  private val next = LongArray(count) { Long.MIN_VALUE }
  private val last = LongArray(count) { Long.MIN_VALUE }
  private val step = LongArray(count)

  fun expected(track: Int): Long = if (next[track] == Long.MIN_VALUE) 0 else next[track] - offset

  fun place(
    track: Int,
    dts: Long,
    pts: Long,
    duration: Long?,
  ): Pair<Long, Long> {
    var shifted = dts + offset
    if (next[track] != Long.MIN_VALUE) {
      val delta = shifted - next[track]
      if (abs(delta) > DTS_DELTA_THRESHOLD) {
        offset -= delta
        shifted -= delta
      }
    }
    if (last[track] != Long.MIN_VALUE && duration == null) {
      val gap = shifted - last[track]
      if (gap > 0) step[track] = if (step[track] == 0L) gap else minOf(step[track], gap)
    }
    last[track] = shifted
    next[track] = shifted + (duration ?: step[track])
    return shifted to pts + (shifted - dts)
  }
}
