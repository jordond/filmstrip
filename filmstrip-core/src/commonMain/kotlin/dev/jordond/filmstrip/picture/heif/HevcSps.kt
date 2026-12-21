package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.color.ChromaFormat
import dev.jordond.filmstrip.color.CodestreamSignal
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.deferring
import dev.jordond.filmstrip.picture.bytes.malformed

internal fun hvccSpsLayout(
  hvcC: ByteView,
  start: Int,
): SpsLayout? = deferring { firstSps(hvcC, start) }?.let { spsLayout(unescape(it)) }

private fun firstSps(
  hvcC: ByteView,
  start: Int,
): ByteArray? {
  hvcC.hvccUnits(start) { type, unit, end -> if (type == SPS_NAL) return hvcC.bytes.copyOfRange(unit, end) }
  return null
}

internal inline fun ByteView.hvccUnits(
  start: Int,
  visit: (type: Int, unit: Int, end: Int) -> Unit,
) {
  var pos = start + HVCC_ARRAYS
  repeat(u8(pos - 1)) {
    val type = u8(pos) and NAL_TYPE_MASK
    val count = u16(pos + 1)
    pos += 3
    repeat(count) {
      val unit = pos + 2
      pos = span(unit, u16(pos).toLong())
      visit(type, unit, pos)
    }
  }
}

internal fun spsSignal(nal: ByteArray): CodestreamSignal? = spsLayout(unescape(nal))?.signal

internal class SpsLayout(
  val signal: CodestreamSignal,
  val chromaFormat: Int,
  val bitDepth: Int,
  val size: Size,
  val vuiFlag: Long,
  val signalType: Long = -1,
  val signalTypeEnd: Long = -1,
  val videoFormat: Int? = null,
)

internal fun spsLayout(rbsp: ByteArray): SpsLayout? = deferring { RbspReader(rbsp).sequenceParameterSet() }

private fun RbspReader.sequenceParameterSet(): SpsLayout {
  if (bits(1) != 0 || bits(6) != SPS_NAL || bits(6) != 0 || bits(3) == 0) malformed()
  skip(4)
  val subLayers = bits(3)
  if (subLayers > MAX_SUB_LAYERS_MINUS1) malformed()
  skip(1)
  profileTierLevel(subLayers)
  ue(MAX_SPS_ID)
  val chromaFormat = ue(MAX_CHROMA_FORMAT)
  if (chromaFormat == ChromaFormat.YUV444) skip(1)
  val width = ue()
  val height = ue()
  if (width == 0 || height == 0) malformed()
  val size = if (flag()) conformanceWindow(width, height, chromaFormat) else Size(width, height)
  val lumaDepth = ue(MAX_BIT_DEPTH_MINUS8) + 8
  val chromaDepth = ue(MAX_BIT_DEPTH_MINUS8) + 8
  val pocLsbBits = ue(MAX_POC_LSB_MINUS4) + 4
  val maxBuffering = subLayerOrdering(if (flag()) subLayers + 1 else 1)
  val (minCb, ctb) = blockSizes()
  if (width % (1 shl minCb) != 0 || height % (1 shl minCb) != 0) malformed()
  if (flag() && flag()) scalingListData()
  skip(2)
  if (flag()) pcm(lumaDepth, chromaDepth, minCb, ctb)
  shortTermRefPicSets(ue(MAX_SHORT_TERM_SETS), maxBuffering)
  if (flag()) repeat(ue(MAX_LONG_TERM_PICS)) { skip(pocLsbBits + 1) }
  skip(2)
  val vuiFlag = at
  if (flag()) return videoSignal(chromaFormat, lumaDepth, size, vuiFlag)
  return SpsLayout(NO_SIGNAL, chromaFormat, lumaDepth, size, vuiFlag)
}

private fun RbspReader.conformanceWindow(
  width: Int,
  height: Int,
  chromaFormat: Int,
): Size {
  val subWidth = if (chromaFormat == 1 || chromaFormat == 2) 2L else 1L
  val subHeight = if (chromaFormat == 1) 2L else 1L
  val sides = subWidth * (ue().toLong() + ue())
  if (sides >= width) malformed()
  val ends = subHeight * (ue().toLong() + ue())
  if (ends >= height) malformed()
  return Size((width - sides).toInt(), (height - ends).toInt())
}

private fun RbspReader.subLayerOrdering(count: Int): Int {
  var buffering = 0
  var reorder = 0
  repeat(count) {
    buffering = ue(MAX_BUFFERING_MINUS1).also { if (it < buffering) malformed() }
    reorder = ue(buffering).also { if (it < reorder) malformed() }
    ueLong()
  }
  return buffering
}

private fun RbspReader.blockSizes(): Pair<Int, Int> {
  val minCb = ue(MAX_CTB_LOG2 - 3) + 3
  val ctb = minCb + ue(MAX_CTB_LOG2 - minCb)
  if (ctb < MIN_CTB_LOG2) malformed()
  val minTb = ue(minCb - 3) + 2
  ue(minOf(ctb, MAX_TB_LOG2) - minTb)
  repeat(2) { ue(ctb - minTb) }
  return minCb to ctb
}

private fun RbspReader.pcm(
  lumaDepth: Int,
  chromaDepth: Int,
  minCb: Int,
  ctb: Int,
) {
  if (bits(4) + 1 > lumaDepth || bits(4) + 1 > chromaDepth) malformed()
  val largest = minOf(ctb, MAX_PCM_LOG2)
  val smallest = ue(largest - 3) + 3
  if (smallest < minOf(minCb, MAX_PCM_LOG2)) malformed()
  ue(largest - smallest)
  skip(1)
}

private fun RbspReader.profileTierLevel(subLayers: Int) {
  skip(GENERAL_PROFILE_BITS + LEVEL_BITS)
  val present = BooleanArray(subLayers * 2) { flag() }
  if (subLayers > 0) skip(2 * (MAX_SUB_LAYERS - subLayers))
  for (layer in 0 until subLayers) {
    if (present[layer * 2]) skip(GENERAL_PROFILE_BITS)
    if (present[layer * 2 + 1]) skip(LEVEL_BITS)
  }
}

private fun RbspReader.scalingListData() {
  for (sizeId in 0 until 4) {
    val step = if (sizeId == 3) 3 else 1
    for (matrixId in 0 until 6 step step) {
      if (!flag()) {
        ue(matrixId / step)
        continue
      }
      if (sizeId > 1) se(MIN_DC_COEFFICIENT, MAX_DC_COEFFICIENT)
      repeat(minOf(MAX_COEFFICIENTS, 1 shl (4 + (sizeId shl 1)))) { se(MIN_DELTA_COEFFICIENT, MAX_DELTA_COEFFICIENT) }
    }
  }
}

private fun RbspReader.shortTermRefPicSets(
  count: Int,
  maxBuffering: Int,
) {
  val sets = ArrayList<Pair<IntArray, IntArray>>(count)
  for (index in 0 until count) {
    sets += if (index != 0 && flag()) predictedSet(sets.last(), maxBuffering) else explicitSet(maxBuffering)
  }
}

private fun RbspReader.explicitSet(maxBuffering: Int): Pair<IntArray, IntArray> {
  val negativeCount = ue(maxBuffering)
  val positiveCount = ue(maxBuffering - negativeCount)
  var poc = 0
  val negative =
    IntArray(negativeCount) {
      poc -= ue(MAX_DELTA_POC_MINUS1) + 1
      skip(1)
      poc
    }
  poc = 0
  val positive =
    IntArray(positiveCount) {
      poc += ue(MAX_DELTA_POC_MINUS1) + 1
      skip(1)
      poc
    }
  return negative to positive
}

private fun RbspReader.predictedSet(
  reference: Pair<IntArray, IntArray>,
  maxBuffering: Int,
): Pair<IntArray, IntArray> {
  val (s0, s1) = reference
  val sign = if (flag()) -1 else 1
  val deltaRps = sign * (ue(MAX_DELTA_POC_MINUS1) + 1)
  val count = s0.size + s1.size
  val useDelta = BooleanArray(count + 1) { flag() || flag() }
  val negative = mutableListOf<Int>()
  for (j in s1.indices.reversed()) if (s1[j] + deltaRps < 0 && useDelta[s0.size + j]) negative += s1[j] + deltaRps
  if (deltaRps < 0 && useDelta[count]) negative += deltaRps
  for (j in s0.indices) if (s0[j] + deltaRps < 0 && useDelta[j]) negative += s0[j] + deltaRps
  val positive = mutableListOf<Int>()
  for (j in s0.indices.reversed()) if (s0[j] + deltaRps > 0 && useDelta[j]) positive += s0[j] + deltaRps
  if (deltaRps > 0 && useDelta[count]) positive += deltaRps
  for (j in s1.indices) if (s1[j] + deltaRps > 0 && useDelta[s0.size + j]) positive += s1[j] + deltaRps
  if (negative.size + positive.size > maxBuffering) malformed()
  return negative.toIntArray() to positive.toIntArray()
}

private fun RbspReader.videoSignal(
  chromaFormat: Int,
  bitDepth: Int,
  size: Size,
  vuiFlag: Long,
): SpsLayout {
  if (flag() && bits(8) == EXTENDED_SAR) skip(32)
  if (flag()) skip(1)
  val signalType = at
  if (!flag()) return SpsLayout(NO_SIGNAL, chromaFormat, bitDepth, size, vuiFlag, signalType, at)
  val videoFormat = bits(3)
  val fullRange = flag()
  val described = flag()
  val signal =
    if (described) {
      CodestreamSignal(bits(8), bits(8), bits(8), fullRange)
    } else {
      CodestreamSignal(null, null, null, fullRange)
    }
  return SpsLayout(signal, chromaFormat, bitDepth, size, vuiFlag, signalType, at, videoFormat)
}

internal fun unescape(nal: ByteArray): ByteArray {
  val out = ByteArray(nal.size)
  var size = 0
  var zeros = 0
  for (byte in nal) {
    if (zeros >= 2 && byte.toInt() == 3) {
      zeros = 0
      continue
    }
    zeros = if (byte.toInt() == 0) zeros + 1 else 0
    out[size++] = byte
  }
  return out.copyOf(size)
}

private class RbspReader(
  private val bytes: ByteArray,
) {
  private val length = bytes.size.toLong() * 8
  private var position = 0L

  val at: Long get() = position

  fun bits(count: Int): Int {
    if (position + count > length) malformed()
    var value = 0
    repeat(count) {
      val at = position.toInt()
      value = (value shl 1) or (bytes[at ushr 3].toInt() ushr (7 - (at and 7)) and 1)
      position++
    }
    return value
  }

  fun flag(): Boolean = bits(1) == 1

  fun skip(count: Int) {
    if (position + count > length) malformed()
    position += count
  }

  fun ue(max: Int = Int.MAX_VALUE): Int {
    val value = ueLong()
    if (value > max) malformed()
    return value.toInt()
  }

  fun ueLong(): Long {
    var zeros = 0
    while (bits(1) == 0) {
      zeros++
      if (zeros > MAX_LEADING_ZEROS) malformed()
    }
    return (1L shl zeros) - 1 + bits(zeros).toLong()
  }

  fun se(
    min: Int,
    max: Int,
  ): Int {
    val code = ue()
    val value = if (code and 1 == 1) (code + 1) / 2 else -(code / 2)
    if (value !in min..max) malformed()
    return value
  }
}

private val NO_SIGNAL = CodestreamSignal(null, null, null, null)

internal const val HVCC_ARRAYS = 23
internal const val NAL_TYPE_MASK = 0x3F
internal const val SPS_NAL = 33

private const val MAX_SUB_LAYERS = 8
private const val MAX_SUB_LAYERS_MINUS1 = 6

private const val GENERAL_PROFILE_BITS = 88
private const val LEVEL_BITS = 8

private const val MAX_SPS_ID = 15
private const val MAX_CHROMA_FORMAT = 3
private const val MAX_BIT_DEPTH_MINUS8 = 8
private const val MAX_POC_LSB_MINUS4 = 12
private const val MAX_BUFFERING_MINUS1 = 15

private const val MIN_CTB_LOG2 = 4
private const val MAX_CTB_LOG2 = 6
private const val MAX_TB_LOG2 = 5
private const val MAX_PCM_LOG2 = 5

private const val MAX_COEFFICIENTS = 64
private const val MIN_DELTA_COEFFICIENT = -128
private const val MAX_DELTA_COEFFICIENT = 127
private const val MIN_DC_COEFFICIENT = -7
private const val MAX_DC_COEFFICIENT = 247

private const val MAX_SHORT_TERM_SETS = 64
private const val MAX_LONG_TERM_PICS = 32
private const val MAX_DELTA_POC_MINUS1 = 32767

private const val EXTENDED_SAR = 255
private const val MAX_LEADING_ZEROS = 31
