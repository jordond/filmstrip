package dev.jordond.filmstrip.media.remux

import kotlinx.io.Buffer
import kotlinx.io.readByteArray

internal const val SPS_64X48: String = "67 42 C0 1E F4 23 D0"
internal const val PPS: String = "68 CE 38 80"
internal const val IDR: String = "65 88 84 00 11 22"
internal const val SLICE: String = "41 9A 00 33 44"
internal const val AUD: String = "09 F0"

internal fun hex(text: String): ByteArray = text.split(' ').map { it.toInt(16).toByte() }.toByteArray()

internal fun annexB(vararg units: String): ByteArray {
  val out = Buffer()
  units.forEachIndexed { i, unit ->
    out.write(if (i == 0) byteArrayOf(0, 0, 0, 1) else byteArrayOf(0, 0, 1))
    out.write(hex(unit))
  }
  return out.readByteArray()
}

internal fun adtsFrame(
  body: Int,
  rateIndex: Int = 3,
): ByteArray {
  val length = body + 7
  val header =
    byteArrayOf(
      0xFF.toByte(),
      0xF1.toByte(),
      ((1 shl 6) or (rateIndex shl 2)).toByte(),
      ((2 shl 6) or (length shr 11)).toByte(),
      ((length shr 3) and 0xFF).toByte(),
      (((length and 7) shl 5) or 0x1F).toByte(),
      0xFC.toByte(),
    )
  return header + ByteArray(body) { it.toByte() }
}

private fun timestamp(
  marker: Int,
  value: Long,
): ByteArray =
  byteArrayOf(
    ((marker shl 4) or (((value shr 30) and 7).toInt() shl 1) or 1).toByte(),
    ((value shr 22) and 0xFF).toByte(),
    ((((value shr 15) and 0x7F).toInt() shl 1) or 1).toByte(),
    ((value shr 7) and 0xFF).toByte(),
    (((value and 0x7F).toInt() shl 1) or 1).toByte(),
  )

internal fun pes(
  streamId: Int,
  pts: Long?,
  payload: ByteArray,
  dts: Long? = null,
): ByteArray {
  val stamps =
    when {
      pts == null -> ByteArray(0)
      dts == null -> timestamp(2, pts)
      else -> timestamp(3, pts) + timestamp(1, dts)
    }
  val flags =
    if (pts == null) {
      0
    } else if (dts == null) {
      0x80
    } else {
      0xC0
    }
  return byteArrayOf(0, 0, 1, streamId.toByte(), 0, 0, 0x80.toByte(), flags.toByte(), stamps.size.toByte()) + stamps +
    payload
}

internal fun tsPackets(
  pid: Int,
  payload: ByteArray,
  randomAccess: Boolean = false,
  size: Int = 188,
): ByteArray {
  val out = Buffer()
  var at = 0
  var first = true
  var counter = 0
  while (at < payload.size || first) {
    val ra = first && randomAccess
    val room = 184 - (if (ra) 2 else 0)
    val take = minOf(room, payload.size - at)
    val stuffing = room - take
    val adaptation = ra || stuffing > 0
    val packet = ByteArray(188)
    packet[0] = 0x47
    packet[1] = (((if (first) 0x40 else 0) or (pid shr 8))).toByte()
    packet[2] = pid.toByte()
    packet[3] = (((if (adaptation) 0x30 else 0x10) or (counter++ and 0xF))).toByte()
    var p = 4
    if (adaptation) {
      val declared = if (ra) 1 + stuffing else stuffing - 1
      packet[p++] = declared.toByte()
      if (declared > 0) {
        packet[p++] = if (ra) 0x40 else 0
        for (i in 0 until declared - 1) packet[p++] = 0xFF.toByte()
      }
    }
    payload.copyInto(packet, p, at, at + take)
    if (size == 192) out.write(byteArrayOf(0, 0, 0, 0))
    out.write(packet)
    at += take
    first = false
  }
  return out.readByteArray()
}

internal fun section(
  tableId: Int,
  body: ByteArray,
): ByteArray {
  val length = body.size + 4
  return byteArrayOf(0) + byteArrayOf(tableId.toByte(), (0xB0 or (length shr 8)).toByte(), length.toByte()) + body +
    ByteArray(4)
}

internal fun pat(pmtPid: Int): ByteArray =
  section(0, byteArrayOf(0, 1, 0xC1.toByte(), 0, 0, 0, 1, (0xE0 or (pmtPid shr 8)).toByte(), pmtPid.toByte()))

internal fun pmt(vararg streams: Pair<Int, Int>): ByteArray {
  val entries = Buffer()
  streams.forEach { (type, pid) ->
    entries.write(byteArrayOf(type.toByte(), (0xE0 or (pid shr 8)).toByte(), pid.toByte(), 0xF0.toByte(), 0))
  }
  return section(
    2,
    byteArrayOf(0, 1, 0xC1.toByte(), 0, 0, 0xE1.toByte(), 0x00, 0xF0.toByte(), 0) + entries.readByteArray(),
  )
}

internal fun transportStream(
  streams: List<Pair<Int, Int>>,
  vararg units: ByteArray,
  size: Int = 188,
): ByteArray {
  val out = Buffer()
  out.write(tsPackets(0, pat(0x100), size = size))
  out.write(tsPackets(0x100, pmt(*streams.toTypedArray()), size = size))
  units.forEach { out.write(it) }
  return out.readByteArray()
}
