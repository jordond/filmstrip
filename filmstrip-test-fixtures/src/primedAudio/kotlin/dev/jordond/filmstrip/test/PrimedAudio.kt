package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.test.MovieBoxes.ascii
import dev.jordond.filmstrip.test.MovieBoxes.box
import dev.jordond.filmstrip.test.MovieBoxes.fullBox
import dev.jordond.filmstrip.test.MovieBoxes.mediaHeader
import dev.jordond.filmstrip.test.MovieBoxes.movieHeader
import dev.jordond.filmstrip.test.MovieBoxes.trackExtends
import dev.jordond.filmstrip.test.MovieBoxes.trackFragment
import dev.jordond.filmstrip.test.MovieBoxes.trackHeader
import dev.jordond.filmstrip.test.MovieBoxes.u32
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

public object PrimedAudio {
  public const val FRAMES: Int = 345

  public const val DELAY: Int = 1600

  public const val RATE: Int = 48_000

  public const val AAC_FRAME: Int = 1024

  public val mediaLength: Duration = (FRAMES * AAC_FRAME).toDouble().div(RATE).seconds

  public val presentedLength: Duration = (FRAMES * AAC_FRAME - DELAY).toDouble().div(RATE).seconds

  public fun mp4(moovLast: Boolean = false): ByteArray {
    val ftyp = box("ftyp", ascii("isom") + u32(0x200) + ascii("isomiso2mp41"))
    val payload = ByteArray(FRAMES * SILENT_FRAME.size) { SILENT_FRAME[it % SILENT_FRAME.size] }
    val mdatHeader = 8
    val moovLength = moov(chunkOffset = 0).size
    val mdatStart = ftyp.size + if (moovLast) 0 else moovLength
    val moov = moov(chunkOffset = mdatStart + mdatHeader)
    val mdat = box("mdat", payload)
    return if (moovLast) ftyp + mdat + moov else ftyp + moov + mdat
  }

  public fun fragmentedMp4(
    edit: Boolean = true,
    fragments: Int = 4,
  ): ByteArray {
    val ftyp = box("ftyp", ascii("iso6") + u32(0x200) + ascii("iso6mp41"))
    val elst = fullBox("elst", 0, u32(1) + u32(0) + u32(DELAY.toLong()) + u16(1) + u16(0))
    val stbl =
      box(
        "stbl",
        fullBox("stsd", 0, u32(1) + mp4a()) + fullBox("stts", 0, u32(0)) + fullBox("stsc", 0, u32(0)) +
          fullBox("stsz", 0, u32(0) + u32(0)) + fullBox("stco", 0, u32(0)),
      )
    val trak =
      box(
        "trak",
        trackHeader(0) + (if (edit) box("edts", elst) else ByteArray(0)) +
          box("mdia", mediaHeader(RATE.toLong(), 0) + soundHandler() + box("minf", soundMedia(stbl))),
      )
    val trex = trackExtends(trackId = 1, defaultDuration = AAC_FRAME.toLong(), defaultSize = SILENT_FRAME.size.toLong())
    val moov = box("moov", movieHeader(RATE.toLong(), 0) + trak + box("mvex", trex))
    val each = FRAMES / fragments
    var out = ftyp + moov
    var laid = 0
    repeat(fragments) { index ->
      val count = if (index == fragments - 1) FRAMES - laid else each
      val durations = if (index == fragments - 1) List(count) { AAC_FRAME.toLong() } else null
      val headerDuration = if (index == 0) AAC_FRAME.toLong() else null
      val payload = ByteArray(count * SILENT_FRAME.size) { SILENT_FRAME[it % SILENT_FRAME.size] }
      out += fragment(index + 1, laid.toLong() * AAC_FRAME, count, headerDuration, durations) + box("mdat", payload)
      laid += count
    }
    return out
  }

  private fun moov(chunkOffset: Int): ByteArray {
    val samples = (FRAMES * AAC_FRAME).toLong()
    val presented = samples - DELAY
    val elst = fullBox("elst", 0, u32(1) + u32(presented) + u32(DELAY.toLong()) + u16(1) + u16(0))
    val stbl =
      box(
        "stbl",
        fullBox("stsd", 0, u32(1) + mp4a()) +
          fullBox("stts", 0, u32(1) + u32(FRAMES.toLong()) + u32(AAC_FRAME.toLong())) +
          fullBox("stsc", 0, u32(1) + u32(1) + u32(FRAMES.toLong()) + u32(1)) +
          fullBox("stsz", 0, u32(SILENT_FRAME.size.toLong()) + u32(FRAMES.toLong())) +
          fullBox("stco", 0, u32(1) + u32(chunkOffset.toLong())),
      )
    val minf = box("minf", soundMedia(stbl))
    val trak =
      box(
        "trak",
        trackHeader(presented) + box("edts", elst) +
          box("mdia", mediaHeader(RATE.toLong(), samples) + soundHandler() + minf),
      )
    return box("moov", movieHeader(RATE.toLong(), presented) + trak)
  }

  private fun soundHandler(): ByteArray =
    fullBox("hdlr", 0, u32(0) + ascii("soun") + ByteArray(12) + ascii("SoundHandler") + byteArrayOf(0))

  private fun soundMedia(stbl: ByteArray): ByteArray =
    fullBox("smhd", 0, u32(0)) + box("dinf", fullBox("dref", 0, u32(1) + fullBox("url ", 0, ByteArray(0), flags = 1))) +
      stbl

  private fun fragment(
    sequence: Int,
    baseTime: Long,
    count: Int,
    headerDuration: Long?,
    durations: List<Long>?,
  ): ByteArray {
    fun build(dataOffset: Long): ByteArray =
      box(
        "moof",
        fullBox("mfhd", 0, u32(sequence.toLong())) +
          trackFragment(1, baseTime, headerDuration, listOf(RunEntries(count, durations, dataOffset))),
      )
    val length = build(0).size
    return build(length + 8L)
  }

  private fun mp4a(): ByteArray {
    val specific = descriptor(5, byteArrayOf(0x11, 0x88.toByte()))
    val config = descriptor(4, byteArrayOf(0x40, 0x15) + u24(0) + u32(0) + u32(0) + specific)
    val es = descriptor(3, u16(1) + byteArrayOf(0) + config + descriptor(6, byteArrayOf(2)))
    val entry = ByteArray(6) + u16(1) + ByteArray(8) + u16(1) + u16(16) + u16(0) + u16(0) + u32(RATE.toLong() shl 16)
    return box("mp4a", entry + fullBox("esds", 0, es))
  }

  private fun descriptor(
    tag: Int,
    body: ByteArray,
  ): ByteArray = byteArrayOf(tag.toByte(), body.size.toByte()) + body

  private val SILENT_FRAME = byteArrayOf(0x01, 0x18, 0x20, 0x07)
}

public object MovieBoxes {
  public fun movieHeader(
    timescale: Long,
    duration: Long,
    version: Int = 0,
  ): ByteArray {
    val rest = u32(0x00010000) + u16(0x0100) + ByteArray(10) + MATRIX + ByteArray(24) + u32(2)
    return fullBox("mvhd", version, times(timescale, duration, version) + rest)
  }

  public fun mediaHeader(
    timescale: Long,
    duration: Long,
    version: Int = 0,
    language: String = "und",
    languageCode: Int? = null,
  ): ByteArray {
    val packed = languageCode ?: language.fold(0) { code, letter -> (code shl 5) or (letter.code - 0x60) }
    return fullBox("mdhd", version, times(timescale, duration, version) + u16(packed) + u16(0))
  }

  public fun trackHeader(
    duration: Long,
    version: Int = 0,
    id: Long = 1,
    enabled: Boolean = true,
  ): ByteArray {
    val times =
      if (version == 1) {
        u64(0) + u64(0) + u32(id) + u32(0) + u64(duration)
      } else {
        u32(0) + u32(0) + u32(id) + u32(0) + u32(duration)
      }
    val rest = ByteArray(8) + u16(0) + u16(0) + u16(0x0100) + u16(0) + MATRIX + u32(0) + u32(0)
    val flags = if (enabled) TRACK_ENABLED_IN_MOVIE else TRACK_IN_MOVIE
    return fullBox("tkhd", version, times + rest, flags = flags)
  }

  public fun handler(handler: String): ByteArray =
    fullBox("hdlr", 0, u32(0) + ascii(handler) + ByteArray(12) + byteArrayOf(0))

  public fun bareTrack(
    duration: Long,
    version: Int = 0,
  ): ByteArray = box("trak", trackHeader(duration, version))

  public fun trackExtends(
    trackId: Long,
    defaultDuration: Long,
    defaultSize: Long = 0,
  ): ByteArray = fullBox("trex", 0, u32(trackId) + u32(1) + u32(defaultDuration) + u32(defaultSize) + u32(0))

  public fun trackFragment(
    trackId: Long,
    baseTime: Long?,
    headerDuration: Long? = null,
    runs: List<RunEntries>,
  ): ByteArray {
    val tfhdFlags = DEFAULT_BASE_IS_MOOF or if (headerDuration != null) DEFAULT_SAMPLE_DURATION else 0
    val tfhd = fullBox("tfhd", 0, u32(trackId) + (headerDuration?.let { u32(it) } ?: ByteArray(0)), flags = tfhdFlags)
    val tfdt = baseTime?.let { fullBox("tfdt", 1, u64(it)) } ?: ByteArray(0)
    return box("traf", tfhd + tfdt + runs.joinBytes { it.box() })
  }

  public fun box(
    type: String,
    payload: ByteArray,
  ): ByteArray = u32(8L + payload.size) + ascii(type) + payload

  public fun fullBox(
    type: String,
    version: Int,
    payload: ByteArray,
    flags: Int = 0,
  ): ByteArray = box(type, byteArrayOf(version.toByte()) + u24(flags) + payload)

  public fun u32(value: Long): ByteArray = ByteArray(4) { (value shr (24 - it * 8)).toByte() }

  public fun u64(value: Long): ByteArray = ByteArray(8) { (value shr (56 - it * 8)).toByte() }

  public fun ascii(text: String): ByteArray = ByteArray(text.length) { text[it].code.toByte() }

  private fun times(
    timescale: Long,
    duration: Long,
    version: Int,
  ): ByteArray =
    if (version == 1) {
      u64(0) + u64(0) + u32(timescale) + u64(duration)
    } else {
      u32(0) + u32(0) + u32(timescale) + u32(duration)
    }
}

private fun u16(value: Int): ByteArray = byteArrayOf((value shr 8).toByte(), value.toByte())

private fun u24(value: Int): ByteArray = byteArrayOf((value shr 16).toByte(), (value shr 8).toByte(), value.toByte())

private val MATRIX =
  u32(0x00010000) + u32(0) + u32(0) + u32(0) + u32(0x00010000) + u32(0) + u32(0) + u32(0) + u32(0x40000000)

private const val TRACK_ENABLED_IN_MOVIE = 3

private const val TRACK_IN_MOVIE = 2

public class RunEntries(
  public val count: Int,
  public val durations: List<Long>? = null,
  public val dataOffset: Long? = null,
) {
  internal fun box(): ByteArray {
    val flags = (if (dataOffset != null) RUN_DATA_OFFSET else 0) or (if (durations != null) RUN_SAMPLE_DURATION else 0)
    val offset = dataOffset?.let { MovieBoxes.u32(it) } ?: ByteArray(0)
    val entries = durations.orEmpty().joinBytes { MovieBoxes.u32(it) }
    return MovieBoxes.fullBox("trun", 0, MovieBoxes.u32(count.toLong()) + offset + entries, flags = flags)
  }
}

private fun <T> List<T>.joinBytes(bytes: (T) -> ByteArray): ByteArray =
  fold(ByteArray(0)) { all, item ->
    all +
      bytes(item)
  }

private const val DEFAULT_BASE_IS_MOOF = 0x020000
private const val DEFAULT_SAMPLE_DURATION = 0x08
private const val RUN_DATA_OFFSET = 0x01
private const val RUN_SAMPLE_DURATION = 0x100
