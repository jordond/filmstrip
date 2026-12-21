package dev.jordond.filmstrip.media.remux

import dev.jordond.filmstrip.picture.heif.spsLayout
import dev.jordond.filmstrip.picture.heif.unescape
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

private const val VPS = 32
private const val SPS = 33
private const val PPS = 34
private const val PROFILE_TIER_LEVEL_END = 15

internal fun hevcConfigOf(track: RemuxTrack): ByteArray =
  track.codecPrivate.takeIf { it.isNotEmpty() } ?: hevcConfigOf(track.parameterSets)

internal fun hevcConfigOf(sets: List<ByteArray>): ByteArray {
  fun typeOf(set: ByteArray) = (set[0].toInt() shr 1) and 0x3F
  val byType = listOf(VPS, SPS, PPS).associateWith { type -> sets.filter { typeOf(it) == type } }
  if (byType.values.any { it.isEmpty() }) malformedRemux("an HEVC stream without its parameter sets")
  if (byType.values.any {
      it.size > MAX_SET_COUNT
    }
  ) {
    malformedRemux("more than $MAX_SET_COUNT HEVC parameter sets of a type")
  }
  if (byType.values.any { units -> units.any { it.size > MAX_SET_BYTES } }) {
    malformedRemux("an HEVC parameter set past $MAX_SET_BYTES bytes")
  }
  val rbsp = unescape(byType.getValue(SPS)[0])
  if (rbsp.size < PROFILE_TIER_LEVEL_END) malformedRemux("an HEVC SPS cut short")
  val layout = spsLayout(rbsp) ?: malformedRemux("an unreadable HEVC SPS")
  val layers = (rbsp[2].toInt() shr 1) and 7
  val nested = rbsp[2].toInt() and 1
  val out = Buffer()
  out.writeByte(1)
  out.write(rbsp, 3, PROFILE_TIER_LEVEL_END)
  out.writeShort(0xF000.toShort())
  out.writeByte(0xFC.toByte())
  out.writeByte((0xFC or layout.chromaFormat).toByte())
  out.writeByte((0xF8 or (layout.bitDepth - 8)).toByte())
  out.writeByte((0xF8 or (layout.bitDepth - 8)).toByte())
  out.writeShort(0)
  out.writeByte(((layers + 1) shl 3 or (nested shl 2) or 3).toByte())
  out.writeByte(byType.size.toByte())
  byType.forEach { (type, units) ->
    out.writeByte(type.toByte())
    out.writeShort(units.size.toShort())
    units.forEach {
      out.writeShort(it.size.toShort())
      out.write(it)
    }
  }
  return out.readByteArray()
}
