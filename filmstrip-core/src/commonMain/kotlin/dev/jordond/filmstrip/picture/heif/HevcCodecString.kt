package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * The codec string a decoder is configured with for an HEVC stream, from the payload of its `hvcC` box.
 *
 * The string follows ISO/IEC 14496-15 Annex E: `hvc1`, the profile space letter when there is one and the profile
 * idc, the general profile compatibility flags in reverse bit order as hex, the tier letter and level idc, then each
 * constraint indicator byte in hex with the trailing zero bytes left off.
 *
 * @param configuration The `hvcC` payload, the record that follows the box header.
 * @return The codec string, or null when the record is shorter than the 13 bytes its fixed part takes.
 */
@InternalFilmstripApi
public fun hevcCodecString(configuration: ByteArray): String? {
  if (configuration.size < HVCC_FIXED_BYTES) return null
  val first = configuration[1].toInt() and BYTE
  val space = first ushr SPACE_SHIFT
  val tier = if (first and TIER_BIT != 0) "H" else "L"
  val profile = first and PROFILE_MASK
  var compatibility = 0
  for (index in 0 until COMPATIBILITY_BYTES) {
    compatibility = (compatibility shl BYTE_BITS) or (configuration[2 + index].toInt() and BYTE)
  }
  val reversed = compatibility.reversedBits()
  val constraints = (0 until CONSTRAINT_BYTES).map { configuration[6 + it].toInt() and BYTE }.dropLastWhile { it == 0 }
  val level = configuration[HVCC_FIXED_BYTES - 1].toInt() and BYTE
  return buildString {
    append("hvc1.")
    if (space > 0) append('A' + space - 1)
    append(profile)
    append('.')
    append(reversed.toUInt().toString(HEX).uppercase())
    append('.')
    append(tier)
    append(level)
    for (byte in constraints) {
      append('.')
      append(byte.toString(HEX).uppercase())
    }
  }
}

private fun Int.reversedBits(): Int {
  var value = this
  var reversed = 0
  repeat(Int.SIZE_BITS) {
    reversed = (reversed shl 1) or (value and 1)
    value = value ushr 1
  }
  return reversed
}

private const val HVCC_FIXED_BYTES = 13
private const val COMPATIBILITY_BYTES = 4
private const val CONSTRAINT_BYTES = 6
private const val BYTE = 0xFF
private const val BYTE_BITS = 8
private const val SPACE_SHIFT = 6
private const val TIER_BIT = 0x20
private const val PROFILE_MASK = 0x1F
private const val HEX = 16
