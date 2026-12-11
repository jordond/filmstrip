package dev.jordond.filmstrip.ffmpeg.internal.motion

import dev.jordond.filmstrip.geometry.Size
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

internal class NutPart(
  val head: ByteArray,
  val frame: ByteArray?,
  val elided: ByteArray,
  val time: Duration,
)

internal class NutStream(
  private val input: InputStream,
) {
  private val head = ByteArrayOutputStream()
  private val codes = arrayOfNulls<FrameCode>(CODES)
  private var timeBases = emptyList<TimeBase>()
  private var elisions = emptyList<ByteArray>()
  private var timeBase = TimeBase(1, 1)
  private var ptsBits = 0
  private var lastPts = 0L

  var size: Size? = null
    private set

  fun next(): NutPart? {
    head.reset()
    while (true) {
      val first = input.read()
      if (first < 0) return ended()
      head.write(first)
      when (first) {
        FILE_ID.first().code -> skip(FILE_ID.length)
        START_CODE -> readPacket()
        else -> return readFrame(first)
      }
    }
  }

  private fun ended(): NutPart? = if (head.size() == 0) null else NutPart(head.toByteArray(), null, NOTHING, lastTime())

  private fun lastTime(): Duration = timeOf(lastPts)

  private fun timeOf(pts: Long): Duration {
    val seconds = pts.floorDiv(timeBase.denominator) * timeBase.numerator
    val ticks = pts.mod(timeBase.denominator) * timeBase.numerator
    return (seconds * NANOS + (ticks.toDouble() * NANOS / timeBase.denominator).toLong()).nanoseconds
  }

  private fun readPacket() {
    var code = START_CODE.toLong()
    repeat(START_CODE_BYTES - 1) { code = (code shl Byte.SIZE_BITS) or byte().toLong() }
    val length = varint().toInt()
    if (length > CHECKED_LENGTH) skip(CHECKSUM_BYTES)
    val body = read(length)
    head.write(body)
    val fields = Fields(body)
    when (code) {
      MAIN_CODE -> fields.readMain()
      STREAM_CODE -> fields.readStream()
      SYNC_CODE -> fields.readSync()
    }
  }

  private fun Fields.readMain() {
    val version = varint()
    if (version > STABLE_VERSION) varint()
    varint()
    varint()
    timeBases = List(varint().toInt()) { TimeBase(varint(), varint()) }
    var pts = 0L
    var multiplier = 1L
    var stream = 0L
    var index = 0
    var elision = 0L
    while (index < CODES) {
      val flags = varint().toInt()
      val fields = varint().toInt()
      if (fields > 0) pts = signed()
      if (fields > 1) multiplier = varint()
      if (fields > 2) stream = varint()
      val low = if (fields > 3) varint() else 0
      val reserved = if (fields > 4) varint() else 0
      val count = if (fields > 5) varint() else multiplier - low
      if (fields > 6) signed()
      if (fields > 7) elision = varint()
      repeat((fields - KNOWN_FIELDS).coerceAtLeast(0)) { varint() }
      var taken = 0
      while (taken < count && index < CODES) {
        if (index != START_CODE) {
          codes[index] = FrameCode(flags, pts, multiplier, low + taken, reserved, elision)
          taken++
        }
        index++
      }
    }
    elisions = listOf(NOTHING) + List(varint().toInt()) { bytes(varint().toInt()) }
  }

  private fun Fields.readStream() {
    varint()
    check(varint() == VIDEO_CLASS) { "The stream $SECOND_FFMPEG wrote holds no picture." }
    bytes(varint().toInt())
    timeBase = timeBases[varint().toInt()]
    ptsBits = varint().toInt()
    repeat(STREAM_LIMITS) { varint() }
    bytes(varint().toInt())
    size = Size(varint().toInt(), varint().toInt())
  }

  private fun Fields.readSync() {
    val coded = varint()
    val base = timeBases[(coded % timeBases.size).toInt()]
    val ticks = coded / timeBases.size
    lastPts =
      (ticks.toBigInteger() * (base.numerator * timeBase.denominator).toBigInteger())
        .divide((base.denominator * timeBase.numerator).toBigInteger())
        .toLong()
  }

  private fun readFrame(first: Int): NutPart {
    val code = checkNotNull(codes[first]) { "The stream $SECOND_FFMPEG wrote could not be read." }
    var flags = code.flags
    if (flags and CODED_FLAGS != 0) flags = flags xor varint().toInt()
    if (flags and STREAM_ID != 0) varint()
    if (flags and CODED_PTS != 0) {
      val coded = varint()
      val span = 1L shl ptsBits
      lastPts = if (coded < span) fullPts(coded, span - 1) else coded - span
    } else {
      lastPts += code.ptsDelta
    }
    var length = if (flags and SIZE_HIGH != 0) code.multiplier * varint() else 0L
    if (flags and MATCH_TIME != 0) varint()
    val elision = if (flags and ELISION != 0) varint() else code.elision
    val reserved = if (flags and RESERVED != 0) varint() else code.reserved
    repeat(reserved.toInt()) { varint() }
    val elided = if (length > ELIDED_LENGTH) NOTHING else elisions[elision.toInt()]
    length += code.low - elided.size
    if (flags and CHECKED != 0) skip(CHECKSUM_BYTES)
    return NutPart(head.toByteArray(), read(length.toInt()), elided, lastTime())
  }

  private fun fullPts(
    coded: Long,
    mask: Long,
  ): Long {
    val floor = lastPts - mask / 2
    return ((coded - floor) and mask) + floor
  }

  private fun read(length: Int): ByteArray =
    input.readNBytes(length).also { if (it.size < length) throw EOFException(CUT_SHORT) }

  private fun skip(bytes: Int) {
    head.write(read(bytes))
  }

  private fun byte(): Int {
    val value = input.read()
    if (value < 0) throw EOFException(CUT_SHORT)
    head.write(value)
    return value
  }

  private fun varint(): Long = varintOf(::byte)

  private class Fields(
    private val body: ByteArray,
  ) {
    private var at = 0

    fun varint(): Long = varintOf { body[at++].toInt() and BYTE_MASK }

    fun signed(): Long {
      val value = varint() + 1
      return if (value and 1 == 1L) -(value shr 1) else value shr 1
    }

    fun bytes(count: Int): ByteArray = body.copyOfRange(at, at + count).also { at += count }
  }

  private class TimeBase(
    val numerator: Long,
    val denominator: Long,
  )

  private class FrameCode(
    val flags: Int,
    val ptsDelta: Long,
    val multiplier: Long,
    val low: Long,
    val reserved: Long,
    val elision: Long,
  )
}

private inline fun varintOf(next: () -> Int): Long {
  var value = 0L
  while (true) {
    val byte = next()
    value = (value shl VARINT_BITS) or (byte and VARINT_MASK).toLong()
    if (byte <= VARINT_MASK) return value
  }
}

private const val FILE_ID = "nut/multimedia container"
private const val START_CODE = 'N'.code
private const val START_CODE_BYTES = 8
private const val CHECKSUM_BYTES = 4
private const val CHECKED_LENGTH = 4096
private const val ELIDED_LENGTH = 4096L
private const val CODES = 256
private const val KNOWN_FIELDS = 8
private const val STREAM_LIMITS = 3
private const val VIDEO_CLASS = 0L
private const val STABLE_VERSION = 3L
private const val NANOS = 1_000_000_000L
private const val VARINT_BITS = 7
private const val VARINT_MASK = 0x7F

private const val MAIN_CODE = 0x4E4D7A561F5F04ADL
private const val STREAM_CODE = 0x4E5311405BF2F9DBL
private const val SYNC_CODE = 0x4E4BE4ADEECA4569L

private const val CODED_PTS = 8
private const val STREAM_ID = 16
private const val SIZE_HIGH = 32
private const val CHECKED = 64
private const val RESERVED = 128
private const val ELISION = 1024
private const val MATCH_TIME = 2048
private const val CODED_FLAGS = 4096

private const val SECOND_FFMPEG = "the ffmpeg that reads a moving clip"
private const val CUT_SHORT = "The frames $SECOND_FFMPEG wrote were cut short."
private val NOTHING = ByteArray(0)
