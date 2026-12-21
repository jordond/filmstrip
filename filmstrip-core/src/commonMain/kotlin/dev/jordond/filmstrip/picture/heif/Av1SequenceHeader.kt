package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.color.ChromaFormat
import dev.jordond.filmstrip.color.CodestreamSignal
import dev.jordond.filmstrip.color.IDENTITY_MATRIX
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.bytes.BitWriter
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.deferring
import dev.jordond.filmstrip.picture.bytes.malformed

internal class Obu(
  val type: Int,
  val start: Int,
  val payload: Int,
  val end: Int,
  val sizeBytes: Int,
)

internal fun ByteView.leadingObus(
  start: Int,
  stop: Int,
): List<Obu> {
  val view = within(stop)
  val found = mutableListOf<Obu>()
  var pos = start
  while (pos < view.end) {
    val header = view.u8(pos)
    if (header and FORBIDDEN_BIT != 0) malformed()
    val type = header ushr 3 and OBU_TYPE_MASK
    if (type !in LEADING_TYPES) break
    val sizeAt = view.span(pos + 1, if (header and EXTENSION_FLAG != 0) 1L else 0L)
    val obu =
      if (header and SIZE_FLAG != 0) {
        val (size, sizeBytes) = view.leb128(sizeAt)
        Obu(type, pos, sizeAt + sizeBytes, view.span(sizeAt + sizeBytes, size), sizeBytes)
      } else {
        Obu(type, pos, sizeAt, view.end, 0)
      }
    found += obu
    pos = obu.end
  }
  return found
}

internal fun ByteView.sequenceHeaderLayouts(
  start: Int,
  stop: Int,
): List<SequenceHeaderLayout?> =
  leadingObus(start, stop)
    .filter { it.type == SEQUENCE_HEADER }
    .map { sequenceHeaderLayout(bytes.copyOfRange(it.payload, it.end)) }

internal fun ByteView.obuHeader(
  obu: Obu,
  payloadSize: Int,
): ByteArray? {
  val header = bytes.copyOfRange(obu.start, obu.payload - obu.sizeBytes)
  if (obu.sizeBytes == 0) return header
  val needed = generateSequence(1) { it + 1 }.first { payloadSize.toLong() ushr (7 * it) == 0L }
  val width = maxOf(needed, obu.sizeBytes)
  if (width > MAX_LEB128_BYTES) return null
  val size =
    ByteArray(width) { index ->
      val more = if (index < width - 1) LEB128_MORE else 0
      ((payloadSize ushr (7 * index) and LEB128_VALUE) or more).toByte()
    }
  return header + size
}

internal class SequenceHeaderLayout(
  val signal: CodestreamSignal,
  val profile: Int,
  val twelveBit: Boolean,
  val bitDepth: Int,
  val mono: Boolean,
  val subsamplingX: Int,
  val subsamplingY: Int,
  val chromaPosition: Int?,
  val description: Long,
  val resume: Long,
  val end: Long,
  val paddingBytes: Int,
  val maxFrame: Size,
  val reducedStill: Boolean,
) {
  val chromaFormat: Int?
    get() = av1ChromaFormat(mono, subsamplingX == 1, subsamplingY == 1)
}

internal fun av1BitDepth(
  highBitDepth: Boolean,
  twelveBit: Boolean,
): Int =
  when {
    !highBitDepth -> EIGHT_BITS
    !twelveBit -> TEN_BITS
    else -> TWELVE_BITS
  }

internal fun av1ChromaFormat(
  mono: Boolean,
  subsampledX: Boolean,
  subsampledY: Boolean,
): Int? =
  when {
    mono -> ChromaFormat.MONOCHROME
    subsampledX && subsampledY -> ChromaFormat.YUV420
    subsampledX -> ChromaFormat.YUV422
    subsampledY -> null
    else -> ChromaFormat.YUV444
  }

internal fun sequenceHeaderLayout(payload: ByteArray): SequenceHeaderLayout? =
  deferring { BitReader(payload).sequenceHeader() }

internal fun sequenceHeaderStating(
  payload: ByteArray,
  target: CodestreamSignal,
): ByteArray? {
  val layout = sequenceHeaderLayout(payload) ?: return null
  if (layout.signal == target) return payload
  val primaries = target.primaries ?: return null
  val transfer = target.transfer ?: return null
  val matrix = target.matrix ?: return null
  val fullRange = target.fullRange ?: return null
  if (matrix == IDENTITY_MATRIX && layout.chromaFormat != ChromaFormat.YUV444) return null
  val srgb = primaries == BT709_PRIMARIES && transfer == SRGB_TRANSFER && matrix == IDENTITY_MATRIX
  if (srgb && !fullRange) return null
  val out = BitWriter(payload.size + DESCRIPTION_BYTES)
  out.copy(payload, 0, layout.description)
  out.write(1, 1)
  out.write(8, primaries)
  out.write(8, transfer)
  out.write(8, matrix)
  if (!srgb) out.write(1, if (fullRange) 1 else 0)
  if (!srgb && !layout.mono && !out.subsampling(layout)) return null
  out.copy(payload, layout.resume, layout.end)
  out.write(1, 1)
  val rewritten = out.aligned() + ByteArray(layout.paddingBytes)
  val check = sequenceHeaderLayout(rewritten) ?: return null
  val kept =
    check.description == layout.description && check.profile == layout.profile &&
      check.twelveBit == layout.twelveBit && check.mono == layout.mono &&
      check.subsamplingX == layout.subsamplingX && check.subsamplingY == layout.subsamplingY &&
      check.chromaPosition == layout.chromaPosition && check.end - check.resume == layout.end - layout.resume
  return rewritten.takeIf { kept && check.signal == target }
}

private fun BitWriter.subsampling(layout: SequenceHeaderLayout): Boolean {
  val x = layout.subsamplingX
  val y = layout.subsamplingY
  val implied =
    when {
      layout.profile == 0 -> 1 to 1
      layout.profile == 1 -> 0 to 0
      layout.twelveBit -> null
      else -> 1 to 0
    }
  if (implied != null && implied != (x to y)) return false
  if (implied == null) {
    if (x == 0 && y == 1) return false
    write(1, x)
    if (x == 1) write(1, y)
  }
  if (x == 1 && y == 1) write(2, layout.chromaPosition ?: 0)
  return true
}

private fun BitReader.sequenceHeader(): SequenceHeaderLayout {
  val profile = bits(3)
  if (profile > MAX_PROFILE) malformed()
  val still = flag()
  val reduced = flag()
  if (reduced && !still) malformed()
  if (reduced) skip(LEVEL_BITS) else operatingPoints()
  val widthBits = bits(4) + 1
  val heightBits = bits(4) + 1
  val maxFrame = Size(bits(widthBits) + 1, bits(heightBits) + 1)
  if (!reduced && flag()) skip(FRAME_ID_LENGTH_BITS)
  skip(SUPERBLOCK_AND_INTRA_FLAGS)
  if (!reduced) interTools()
  skip(SUPERRES_CDEF_RESTORATION_FLAGS)
  return colorConfig(profile, maxFrame, reduced)
}

private fun BitReader.operatingPoints() {
  var decoderModel = false
  var bufferDelayBits = 0
  if (flag()) {
    skip(TIMING_TICK_BITS)
    if (flag()) uvlc()
    decoderModel = flag()
    if (decoderModel) {
      bufferDelayBits = bits(5) + 1
      skip(DECODER_MODEL_BITS)
    }
  }
  val initialDisplayDelay = flag()
  repeat(bits(5) + 1) {
    skip(OPERATING_POINT_IDC_BITS)
    if (bits(LEVEL_BITS) > MAX_LEVEL_WITHOUT_TIER) skip(1)
    if (decoderModel && flag()) skip(2 * bufferDelayBits + 1)
    if (initialDisplayDelay && flag()) skip(4)
  }
}

private fun BitReader.interTools() {
  skip(COMPOUND_WARP_FILTER_FLAGS)
  val orderHint = flag()
  if (orderHint) skip(2)
  val screenContent = if (flag()) SELECT_SCREEN_CONTENT_TOOLS else bits(1)
  if (screenContent > 0 && !flag()) skip(1)
  if (orderHint) skip(3)
}

private fun BitReader.colorConfig(
  profile: Int,
  maxFrame: Size,
  reduced: Boolean,
): SequenceHeaderLayout {
  val highBitDepth = flag()
  val twelveBit = profile == 2 && highBitDepth && flag()
  val mono = profile != 1 && flag()
  val description = at
  val described = flag()
  val primaries = if (described) bits(8) else null
  val transfer = if (described) bits(8) else null
  val matrix = if (described) bits(8) else null
  val srgb = primaries == BT709_PRIMARIES && transfer == SRGB_TRANSFER && matrix == IDENTITY_MATRIX
  val fullRange = (srgb && !mono) || flag()
  val (x, y) =
    when {
      mono -> 1 to 1
      srgb -> 0 to 0
      profile == 0 -> 1 to 1
      profile == 1 -> 0 to 0
      twelveBit -> bits(1).let { first -> first to if (first == 1) bits(1) else 0 }
      else -> 1 to 0
    }
  val chromaPosition = if (!mono && !srgb && x == 1 && y == 1) bits(2) else null
  val resume = at
  if (!mono) skip(1)
  skip(1)
  val end = at
  if (!flag()) malformed()
  while (at % 8 != 0L) if (flag()) malformed()
  val padding = remainingBytes()
  if (padding.any { it != 0.toByte() }) malformed()
  val signal = CodestreamSignal(primaries, transfer, matrix, fullRange)
  return SequenceHeaderLayout(
    signal = signal,
    profile = profile,
    twelveBit = twelveBit,
    bitDepth = av1BitDepth(highBitDepth, twelveBit),
    mono = mono,
    subsamplingX = x,
    subsamplingY = y,
    chromaPosition = chromaPosition,
    description = description,
    resume = resume,
    end = end,
    paddingBytes = padding.size,
    maxFrame = maxFrame,
    reducedStill = reduced,
  )
}

private fun BitReader.uvlc() {
  var zeros = 0
  while (!flag()) zeros++
  if (zeros < UVLC_MAX_ZEROS) skip(zeros)
}

private fun ByteView.leb128(at: Int): Pair<Long, Int> {
  var value = 0L
  for (index in 0 until MAX_LEB128_BYTES) {
    val byte = u8(at + index)
    value = value or ((byte and LEB128_VALUE).toLong() shl (7 * index))
    if (byte and LEB128_MORE == 0) {
      if (value > MAX_OBU_SIZE) malformed()
      return value to index + 1
    }
  }
  malformed()
}

private class BitReader(
  private val bytes: ByteArray,
) {
  private val length = bytes.size.toLong() * 8
  var at = 0L
    private set

  fun bits(count: Int): Int {
    skip(count)
    var value = 0
    for (position in at - count until at) {
      val index = position.toInt()
      value = (value shl 1) or (bytes[index ushr 3].toInt() ushr (7 - (index and 7)) and 1)
    }
    return value
  }

  fun flag(): Boolean = bits(1) == 1

  fun skip(count: Int) {
    if (count < 0 || at + count > length) malformed()
    at += count
  }

  fun remainingBytes(): ByteArray = bytes.copyOfRange((at / 8).toInt(), bytes.size)
}

internal const val SEQUENCE_HEADER = 1
private const val TEMPORAL_DELIMITER = 2
private const val METADATA = 5
private const val PADDING = 15
private val LEADING_TYPES = setOf(SEQUENCE_HEADER, TEMPORAL_DELIMITER, METADATA, PADDING)

private const val FORBIDDEN_BIT = 0x80
private const val OBU_TYPE_MASK = 0xF
private const val EXTENSION_FLAG = 0x04
private const val SIZE_FLAG = 0x02
private const val MAX_LEB128_BYTES = 8
private const val LEB128_VALUE = 0x7F
private const val LEB128_MORE = 0x80
private const val MAX_OBU_SIZE = 0xFFFFFFFFL

private const val MAX_PROFILE = 2
private const val LEVEL_BITS = 5
private const val MAX_LEVEL_WITHOUT_TIER = 7
private const val OPERATING_POINT_IDC_BITS = 12

private const val TIMING_TICK_BITS = 64

private const val DECODER_MODEL_BITS = 42

private const val FRAME_ID_LENGTH_BITS = 7

private const val SUPERBLOCK_AND_INTRA_FLAGS = 3

private const val COMPOUND_WARP_FILTER_FLAGS = 4

private const val SUPERRES_CDEF_RESTORATION_FLAGS = 3

private const val SELECT_SCREEN_CONTENT_TOOLS = 2
private const val UVLC_MAX_ZEROS = 32

private const val BT709_PRIMARIES = 1
private const val SRGB_TRANSFER = 13
private const val EIGHT_BITS = 8
private const val TEN_BITS = 10
private const val TWELVE_BITS = 12

private const val DESCRIPTION_BYTES = 4
