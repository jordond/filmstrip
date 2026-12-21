package dev.jordond.filmstrip.media3.internal.bounds

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

internal data class Mp4TrackSpec(
  val handler: String,
  val samples: Int,
  val timescale: Int,
  val sampleTicks: Int,
  val sampleBytes: Int,
  val entry: String,
  val syncEvery: Int = 1,
  val movieDuration: Int? = null,
  val mediaDuration: Int? = null,
  val edits: Pair<Int, Int>? = null,
  val editsAfterMedia: Boolean = false,
  val handlerLast: Boolean = false,
  val largeSize: Boolean = false,
  val paddingBeforeMedia: Int = 0,
  val brokenMediaSize: Boolean = false,
  val perChunk: Int = 1,
  val countedSamples: Int = samples,
  val nestedEdits: Int = 0,
  val chapters: Int? = null,
  val sizesFirst: Boolean = false,
  val compactSizes: Boolean = false,
  val boxBeforeSizes: Int = 0,
  val firstOffset: Int? = null,
  val firstSync: Int = 1,
  val emptyChunks: Boolean = false,
  val largeTables: Boolean = false,
  val moreEdits: List<Pair<Int, Int>> = emptyList(),
  val zeroCountOffset: Boolean = false,
  val emptyTimes: Boolean = false,
  val chunkRuns: Int = 1,
  val chunkSamples: Int = 1,
  val firstChunk: Int = 1,
  val shortSizes: Boolean = false,
  val firstTicks: Int = sampleTicks,
  val afterMedia: ByteArray = ByteArray(0),
  val channels: Int = 1,
  val compactTopBit: Boolean = false,
) {
  val movieTicks: Int get() = movieDuration ?: (samples.toLong() * sampleTicks * MOVIE_TIMESCALE / timescale).toInt()
  val mediaTicks: Int get() = mediaDuration ?: (samples * sampleTicks)

  fun sample(seed: Int): ByteArray {
    if (handler != "text") return ByteArray(sampleBytes) { (seed + it).toByte() }
    if (sampleBytes < TEXT_LENGTH_BYTES) return ByteArray(sampleBytes)
    return byteArrayOf(0, (sampleBytes - 2).toByte()) + ByteArray(sampleBytes - 2) { ('a' + seed % 20).code.toByte() }
  }
}

private fun storedOrder(tracks: Array<out Mp4TrackSpec>): List<Pair<Int, Int>> =
  (0 until tracks.maxOf { (it.samples + it.perChunk - 1) / it.perChunk }).flatMap { chunk ->
    tracks.flatMapIndexed { track, spec ->
      (chunk * spec.perChunk until minOf((chunk + 1) * spec.perChunk, spec.samples)).map { track to it }
    }
  }

internal fun mp4Of(
  vararg tracks: Mp4TrackSpec,
  brand: String = "isom",
  moovLast: Boolean = false,
  headerLast: Boolean = false,
  largeMovie: Boolean = false,
  gapless: String? = null,
  stored: List<Pair<Int, Int>>? = null,
): ByteArray {
  val order = stored ?: storedOrder(tracks)
  val ftyp = box("ftyp") { text(brand).int(0).text(brand) }

  fun moov(dataAt: Int): ByteArray {
    val offsets = tracks.map { IntArray(it.samples) }
    var at = dataAt
    order.forEach { (track, index) ->
      offsets[track][index] = at
      at += tracks[track].sampleBytes
    }
    val traks = tracks.mapIndexed { index, spec -> spec.trak(index + 1, offsets[index]) }
    val header = mvhd(tracks.maxOf { it.movieTicks })
    return box("moov", largeMovie) {
      (if (headerLast) traks + header else listOf(header) + traks).forEach(::bytes)
      gapless?.let { bytes(gaplessComment(it)) }
    }
  }

  val media = ByteArrayOutputStream()
  order.forEach { (track, index) -> media.write(tracks[track].sample(track * 101 + index * 7)) }
  val mdat = box("mdat") { bytes(media.toByteArray()) }
  return if (moovLast) {
    ftyp + mdat + moov(ftyp.size + BOX_HEADER)
  } else {
    val moovSize = moov(0).size
    ftyp + moov(ftyp.size + moovSize + BOX_HEADER) + mdat
  }
}

private fun Mp4TrackSpec.trak(
  id: Int,
  offsets: IntArray,
): ByteArray {
  val tkhd =
    box("tkhd") {
      int(1)
        .int(0)
        .int(0)
        .int(id)
        .int(0)
        .int(movieTicks)
      int(0).int(0).int(0).int(0)
      listOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000).forEach(::int)
      int(176 shl 16).int(144 shl 16)
    }
  val edts =
    edits?.let { (duration, mediaTime) ->
      box("edts") {
        bytes(
          box("elst") {
            int(0).int(1 + moreEdits.size)
            (listOf(duration to mediaTime) + moreEdits).forEach { (length, time) -> int(length).int(time).int(0x10000) }
          },
        )
      }
    } ?: ByteArray(0)
  val mdhd =
    box("mdhd") {
      int(0)
        .int(0)
        .int(0)
        .int(timescale)
        .int(mediaTicks)
        .int(0x55c40000)
    }
  val hdlr =
    box("hdlr") {
      int(0)
        .int(0)
        .text(handler)
        .int(0)
        .int(0)
        .int(0)
        .int(0)
    }
  val minf = box("minf") { bytes(tables(offsets)) }
  val mdia = box("mdia") { (if (handlerLast) listOf(mdhd, minf, hdlr) else listOf(mdhd, hdlr, minf)).forEach(::bytes) }
  if (brokenMediaSize) byteArrayOf(0, 0, 0, 5).copyInto(mdia)
  val padding = if (paddingBeforeMedia > 0) box("free") { bytes(ByteArray(paddingBeforeMedia)) } else ByteArray(0)
  return box("trak", largeSize) {
    bytes(tkhd)
    if (!editsAfterMedia) bytes(edts)
    if (nestedEdits > 0) bytes((1..nestedEdits).fold(ByteArray(0)) { inner, _ -> box("edts") { bytes(inner) } })
    chapters?.let { id -> bytes(box("tref") { bytes(box("chap") { int(id) }) }) }
    bytes(padding).bytes(mdia)
    if (editsAfterMedia) bytes(edts)
    bytes(afterMedia)
  }
}

private fun Mp4TrackSpec.tables(offsets: IntArray): ByteArray =
  box("stbl") {
    bytes(box("stsd") { int(0).int(1).bytes(sampleEntry()) })
    if (sizesFirst) bytes(sizes())
    bytes(
      box("stts") {
        int(0)
        when {
          samples == 0 || emptyTimes -> {
            int(0)
          }
          firstTicks == sampleTicks -> {
            int(1).int(samples).int(sampleTicks)
          }
          else -> {
            int(2)
              .int(1)
              .int(firstTicks)
              .int(samples - 1)
              .int(sampleTicks)
          }
        }
      },
    )
    firstOffset?.let { offset ->
      bytes(
        box("ctts") {
          int(0).int(if (zeroCountOffset) 2 else 1)
          if (zeroCountOffset) int(0).int(0)
          int(samples).int(offset)
        },
      )
    }
    if (syncEvery > 1) {
      val syncs = (firstSync - 1 until samples step syncEvery).map { it + 1 }
      bytes(box("stss") { int(0).int(syncs.size).also { syncs.forEach(::int) } })
    }
    bytes(
      box("stsc") {
        int(0).int(chunkRuns)
        if (chunkRuns > 0) int(firstChunk).int(chunkSamples).int(1)
      },
    )
    if (boxBeforeSizes > 0) bytes(box("junk") { bytes(ByteArray(boxBeforeSizes)) })
    if (!sizesFirst) bytes(sizes())
    bytes(box("stco") { if (emptyChunks) int(0).int(0) else int(0).int(samples).also { offsets.forEach(::int) } })
  }

private fun Mp4TrackSpec.sizes(): ByteArray {
  if (shortSizes) return box("stsz") { int(0).int(0).int(countedSamples).int(sampleBytes) }
  if (!compactSizes) return box("stsz", largeTables) { int(0).int(sampleBytes).int(countedSamples) }
  return box("stz2") {
    int(0).int(if (compactTopBit) Int.MIN_VALUE or COMPACT_SIZE_BITS else COMPACT_SIZE_BITS).int(countedSamples)
    repeat(countedSamples) { bytes(byteArrayOf((sampleBytes shr Byte.SIZE_BITS).toByte(), sampleBytes.toByte())) }
  }
}

private fun Mp4TrackSpec.sampleEntry(): ByteArray =
  box(entry) {
    int(0).int(1)
    if (handler == "vide") {
      bytes(ByteArray(16)).int((176 shl 16) or 144).bytes(ByteArray(50))
    } else {
      bytes(ByteArray(8)).int((channels shl 16) or 16).int(0).int(8000 shl 16)
    }
  }

internal fun boxOf(
  type: String,
  content: ByteArray,
): ByteArray = box(type) { bytes(content) }

private fun gaplessComment(value: String): ByteArray {
  val mean = box("mean") { int(0).text("com.apple.iTunes") }
  val name = box("name") { int(0).text("iTunSMPB") }
  val data = box("data") { int(1).int(0).text(value) }
  val list = box("ilst") { bytes(box("----") { bytes(mean).bytes(name).bytes(data) }) }
  return box("udta") { bytes(box("meta") { int(0).bytes(list) }) }
}

private fun mvhd(duration: Int): ByteArray =
  box("mvhd") {
    int(0)
      .int(0)
      .int(0)
      .int(MOVIE_TIMESCALE)
      .int(duration)
      .bytes(ByteArray(80))
  }

private class Boxed {
  private val written = ByteArrayOutputStream()
  private val output = DataOutputStream(written)

  fun int(value: Int): Boxed = apply { output.writeInt(value) }

  fun text(value: String): Boxed = apply { output.writeBytes(value) }

  fun bytes(value: ByteArray): Boxed = apply { output.write(value) }

  fun toByteArray(): ByteArray = written.toByteArray()
}

private fun box(
  type: String,
  large: Boolean = false,
  body: Boxed.() -> Unit,
): ByteArray {
  val content = Boxed().apply(body).toByteArray()
  val head = Boxed()
  if (large) {
    head
      .int(1)
      .text(type)
      .int(0)
      .int(content.size + BOX_HEADER * 2)
  } else {
    head.int(content.size + BOX_HEADER).text(type)
  }
  return head.bytes(content).toByteArray()
}

internal const val MOVIE_TIMESCALE = 1000
private const val TEXT_LENGTH_BYTES = 2
private const val COMPACT_SIZE_BITS = 16
private const val BOX_HEADER = 8
