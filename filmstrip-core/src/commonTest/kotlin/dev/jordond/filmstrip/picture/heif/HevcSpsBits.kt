package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.color.CodestreamSignal
import dev.jordond.filmstrip.picture.fixtures.box
import dev.jordond.filmstrip.picture.fixtures.bytes

internal class Bits {
  private val bits = ArrayList<Boolean>()

  val size: Int get() = bits.size

  fun u(
    count: Int,
    value: Long,
  ): Bits = apply { for (bit in count - 1 downTo 0) bits += (value ushr bit) and 1L == 1L }

  fun u(
    count: Int,
    value: Int,
  ): Bits = u(count, value.toLong())

  fun flag(set: Boolean): Bits = u(1, if (set) 1 else 0)

  fun ue(value: Int): Bits = ue(value.toLong())

  fun ue(value: Long): Bits {
    val code = value + 1
    val length = Long.SIZE_BITS - code.countLeadingZeroBits()
    return u(length - 1, 0).u(length, code)
  }

  fun se(value: Int): Bits = ue(if (value > 0) 2 * value - 1 else -2 * value)

  fun rbsp(
    count: Int = size,
    stop: Boolean = true,
  ): ByteArray {
    val length = if (stop) count + 1 else count
    val packed = ByteArray((length + 7) / 8)
    for (at in 0 until length) {
      if (at == count || bits[at]) packed[at / 8] = (packed[at / 8].toInt() or (0x80 ushr (at % 8))).toByte()
    }
    return packed
  }
}

internal fun escape(rbsp: ByteArray): ByteArray {
  val out = ArrayList<Byte>()
  var zeros = 0
  for (byte in rbsp) {
    val value = byte.toInt() and 0xFF
    if (zeros >= 2 && value <= 3) {
      out += 3
      zeros = 0
    }
    out += byte
    zeros = if (value == 0) zeros + 1 else 0
  }
  return out.toByteArray()
}

internal class SpsShape(
  val subLayers: List<Pair<Boolean, Boolean>> = emptyList(),
  val spsId: Int = 0,
  val chromaFormat: Int = 1,
  val width: Int = SIDE,
  val height: Int = SIDE,
  val conformanceWindow: List<Int>? = null,
  val bitDepthMinus8: Int = 0,
  val pocLsbMinus4: Int = 4,
  val orderingForAll: Boolean = false,
  val ordering: List<Triple<Int, Int, Long>> = listOf(Triple(15, 0, 0L)),
  val blockSizes: List<Int> = listOf(0, 3, 0, 3, 0, 0),
  val scalingLists: (Bits.() -> Unit)? = null,
  val pcm: List<Int>? = null,
  val shortTermSets: Bits.() -> Unit = { ue(0) },
  val longTermPocs: List<Int>? = null,
  val vui: (Bits.() -> Unit)? = null,
  val nalType: Int = 33,
  val layer: Int = 0,
) {
  fun bits(): Bits =
    Bits().apply {
      u(1, 0).u(6, nalType).u(6, layer).u(3, 1)
      u(4, 0).u(3, subLayers.size).flag(true)
      profile().u(8, MAIN_LEVEL)
      subLayers.forEach { (hasProfile, hasLevel) -> flag(hasProfile).flag(hasLevel) }
      if (subLayers.isNotEmpty()) repeat(8 - subLayers.size) { u(2, 0) }
      subLayers.forEach { (hasProfile, hasLevel) ->
        if (hasProfile) profile()
        if (hasLevel) u(8, MAIN_LEVEL - 3)
      }
      ue(spsId).ue(chromaFormat)
      if (chromaFormat == 3) flag(false)
      ue(width).ue(height)
      flag(conformanceWindow != null)
      conformanceWindow?.forEach { ue(it) }
      ue(bitDepthMinus8).ue(bitDepthMinus8).ue(pocLsbMinus4).flag(orderingForAll)
      val layers = if (orderingForAll) subLayers.size + 1 else 1
      val first = if (orderingForAll) 0 else ordering.lastIndex
      repeat(layers) {
        val (buffering, reorder, latency) = ordering.getOrElse(first + it) { ordering.last() }
        ue(buffering).ue(reorder).ue(latency)
      }
      blockSizes.forEach { ue(it) }
      flag(scalingLists != null)
      scalingLists?.invoke(this)
      flag(false).flag(true).flag(pcm != null)
      pcm?.let { (lumaDepth, chromaDepth, smallest, difference) ->
        u(4, lumaDepth).u(4, chromaDepth)
        ue(smallest).ue(difference).flag(true)
      }
      shortTermSets()
      flag(longTermPocs != null)
      longTermPocs?.let { pocs ->
        ue(pocs.size)
        pocs.forEach { u(pocLsbMinus4 + 4, it).flag(true) }
      }
      flag(true).flag(false).flag(vui != null)
      vui?.invoke(this)
    }

  fun nal(): ByteArray = escape(bits().rbsp())

  private fun Bits.profile(): Bits = u(8, 3).u(32, 0x10000000L).u(4, 0b1001).u(44, 0)

  private companion object {
    const val SIDE = 64
    const val MAIN_LEVEL = 93
  }
}

internal val PCM = listOf(7, 7, 0, 1)

internal fun scalingLists(
  present: Boolean = true,
  dc: Int? = null,
  coefficient: Int? = null,
  reference: Int? = null,
  spread: Int = 256,
): Bits.() -> Unit =
  {
    flag(present)
    var firstDc = true
    var firstCoefficient = true
    if (present) {
      for (sizeId in 0 until 4) {
        val step = if (sizeId == 3) 3 else 1
        for (matrixId in 0 until 6 step step) {
          if ((sizeId + matrixId / step) % 2 == 0) {
            flag(false).ue(if (sizeId == 3 && reference != null) reference else matrixId / step)
            continue
          }
          flag(true)
          if (sizeId > 1) se(dc?.takeIf { firstDc } ?: if (matrixId % 2 == 0) -7 else 247).also { firstDc = false }
          repeat(minOf(64, 1 shl (4 + sizeId * 2))) {
            se(coefficient?.takeIf { firstCoefficient } ?: ((it * 37 + matrixId) % spread - spread / 2))
            firstCoefficient = false
          }
        }
      }
    }
  }

internal fun vui(
  aspect: Int? = null,
  overscan: Boolean? = null,
  fullRange: Boolean? = null,
  color: Triple<Int, Int, Int>? = null,
): Bits.() -> Unit =
  {
    flag(aspect != null)
    aspect?.let { idc ->
      u(8, idc)
      if (idc == 255) u(16, 4).u(16, 3)
    }
    flag(overscan != null)
    overscan?.let { flag(it) }
    flag(fullRange != null)
    if (fullRange != null) {
      u(3, 5).flag(fullRange).flag(color != null)
      color?.let { (primaries, transfer, matrix) -> u(8, primaries).u(8, transfer).u(8, matrix) }
    }
    repeat(4) { flag(false) }
  }

internal fun hvccOf(
  vararg units: ByteArray,
  lengthSizeMinusOne: Int = 3,
): ByteArray =
  box(
    "hvcC",
    bytes {
      val lengthSize = 0x0C or lengthSizeMinusOne
      raw(ByteArray(22).also { it[0] = 1 }.also { it[16] = 0xFD.toByte() }.also { it[21] = lengthSize.toByte() })
      u8(units.size)
      units.forEach { unit -> u8(0x80 or (unit[0].toInt() ushr 1 and 0x3F)).u16(1).u16(unit.size).raw(unit) }
    },
  )

internal val VPS_NAL = byteArrayOf(0x40, 0x01, 0x0C, 0x01, 0xFF.toByte(), 0xFF.toByte())
internal val PPS_NAL = byteArrayOf(0x44, 0x01, 0xC1.toByte(), 0x71, 0x81.toByte(), 0x12)

internal fun minimalVui(signal: CodestreamSignal): Bits.() -> Unit =
  {
    flag(false).flag(false)
    signalType(signal, videoFormat = 5)
    repeat(7) { flag(false) }
  }

internal fun fullVui(
  signal: CodestreamSignal?,
  videoFormat: Int = 2,
  tail: Boolean = true,
  extension: Boolean = false,
): Bits.() -> Unit =
  {
    flag(true).u(8, 255).u(16, 4).u(16, 3)
    flag(true).flag(true)
    if (signal == null) flag(false) else signalType(signal, videoFormat)
    if (tail) {
      flag(true).ue(1).ue(2)
      flag(false).flag(false).flag(false)
      flag(true).ue(1).ue(2)
      ue(3).ue(4)
      flag(true).u(32, 1001L).u(32, 60000L)
      flag(true).ue(0).flag(false)
      flag(true).flag(true).flag(false)
      flag(true).ue(0).ue(2)
      ue(1).ue(15).ue(15)
      flag(extension)
      if (extension) flag(true).u(3, 0).u(4, 0).u(9, 0b101010101)
    }
  }

private fun Bits.signalType(
  signal: CodestreamSignal,
  videoFormat: Int,
) {
  flag(true).u(3, videoFormat).flag(signal.fullRange == true).flag(signal.matrix != null)
  if (signal.matrix != null) u(8, signal.primaries ?: 2).u(8, signal.transfer ?: 2).u(8, signal.matrix)
}
