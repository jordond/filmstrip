package dev.jordond.filmstrip.media.remux

import kotlinx.io.Buffer

internal class LongList {
  private var items = LongArray(16)

  var size: Int = 0
    private set

  fun add(value: Long) {
    if (size == items.size) items = items.copyOf(size * 2)
    items[size++] = value
  }

  operator fun get(index: Int): Long = items[index]

  operator fun set(
    index: Int,
    value: Long,
  ) {
    items[index] = value
  }

  fun toArray(): LongArray = items.copyOf(size)
}

internal class TrackSamples {
  val pts = LongList()
  val sizes = LongList()
  val durations = LongList()
  val keys = LongList()
  val chunkOffsets = LongList()
  val chunkCounts = LongList()
  var lastPadding: Long = 0
  var head: ByteArray? = null
}

internal class SampleTables(
  val tracks: List<RemuxTrack>,
) {
  val samples: List<TrackSamples> = List(tracks.size) { TrackSamples() }
  val arrival = LongList()
  var payloadBytes: Long = 0
    private set
  private var lastTrack = -1

  fun add(packet: RemuxPacket) {
    if (arrival.size >= MAX_SAMPLES) {
      malformedRemux("more than $MAX_SAMPLES samples, the most $MAX_TABLE_BYTES bytes of sample tables hold")
    }
    val table = samples[packet.track]
    if (packet.track != lastTrack) {
      table.chunkOffsets.add(payloadBytes)
      table.chunkCounts.add(0)
      lastTrack = packet.track
    }
    val chunk = table.chunkCounts.size - 1
    table.chunkCounts[chunk] = table.chunkCounts[chunk] + 1
    if (packet.isKey) table.keys.add(table.pts.size.toLong())
    table.pts.add(packet.pts)
    table.sizes.add(packet.size)
    table.durations.add(packet.duration ?: -1)
    table.lastPadding = packet.discardPaddingNanos
    if (table.head == null) table.head = packet.head
    arrival.add(packet.track.toLong())
    payloadBytes += packet.size
  }
}

internal class TrackTiming(
  val track: RemuxTrack,
  val table: TrackSamples,
) {
  val count: Int = table.pts.size
  private val ptsValues = table.pts.toArray()
  private val times = decodeTimesOf(ptsValues)
  val deltas = LongArray(count)
  val offsets: LongArray = times.offsets
  private val minPts: Long = ptsValues.min()
  val start: Long
  val mediaDuration: Long
  val editStart: Long
  val editLength: Long

  init {
    val decode = times.decode
    for (i in 0 until count - 1) deltas[i] = decode[i + 1] - decode[i]
    val known = table.durations[count - 1]
    val last =
      when {
        known >= 0 -> known
        count > 1 -> deltas[count - 2]
        else -> track.defaultDuration ?: 0
      }
    deltas[count - 1] = last
    mediaDuration = decode[count - 1] + last
    val maxPts = ptsValues.max()
    val preSkip = nanosToTicks(track.codecDelayNanos, track.timescale)
    start = minPts + preSkip
    editStart = times.shift + preSkip
    val padding = nanosToTicks(table.lastPadding, track.timescale)
    val regular =
      when {
        count > 1 -> deltas[count - 2]
        else -> track.defaultDuration ?: last
      }
    val audible = if (padding > 0) minOf(last, maxOf(0, regular - padding)) else last
    editLength = maxOf(0, maxPts - minPts + times.shift + audible - editStart)
  }

  fun sampleTable(
    wide: Boolean,
    dataStart: Long,
  ): Buffer {
    val out = Buffer()
    out.box("stbl") {
      fullBox("stsd", 0, 0) {
        writeInt(1)
        write(sampleEntryOf(track, table.head))
      }
      fullBox("stts", 0, 0) { runs(deltas) }
      if (offsets.any { it != 0L }) {
        fullBox("ctts", 0, 0) {
          if (offsets.any { it > 0xFFFFFFFFL }) malformedRemux("a composition offset past 32 bits")
          runs(offsets)
        }
      }
      if (track.kind == RemuxKind.Video && table.keys.size < count) {
        fullBox("stss", 0, 0) {
          writeInt(table.keys.size)
          for (i in 0 until table.keys.size) writeInt((table.keys[i] + 1).toInt())
        }
      }
      fullBox("stsc", 0, 0) { chunkRuns() }
      fullBox("stsz", 0, 0) {
        writeInt(0)
        writeInt(count)
        for (i in 0 until count) writeInt(table.sizes[i].toInt())
      }
      val chunks = table.chunkOffsets.size
      if (wide) {
        fullBox("co64", 0, 0) {
          writeInt(chunks)
          for (i in 0 until chunks) writeLong(dataStart + table.chunkOffsets[i])
        }
      } else {
        fullBox("stco", 0, 0) {
          writeInt(chunks)
          for (i in 0 until chunks) writeInt((dataStart + table.chunkOffsets[i]).toInt())
        }
      }
    }
    return out
  }

  private fun Buffer.runs(values: LongArray) {
    val counts = LongList()
    val seen = LongList()
    for (value in values) {
      if (value !in 0..0xFFFFFFFFL) malformedRemux("a duration or offset of $value ticks does not fit 32 bits")
      val last = seen.size - 1
      if (last >= 0 && seen[last] == value) {
        counts[last] = counts[last] + 1
      } else {
        seen.add(value)
        counts.add(1)
      }
    }
    writeInt(seen.size)
    for (i in 0 until seen.size) {
      writeInt(counts[i].toInt())
      writeInt(seen[i].toInt())
    }
  }

  private fun Buffer.chunkRuns() {
    val entries = ArrayList<Pair<Int, Long>>()
    for (i in 0 until table.chunkCounts.size) {
      val per = table.chunkCounts[i]
      if (entries.lastOrNull()?.second != per) entries += (i + 1) to per
    }
    writeInt(entries.size)
    for ((first, per) in entries) {
      writeInt(first)
      writeInt(per.toInt())
      writeInt(1)
    }
  }
}
