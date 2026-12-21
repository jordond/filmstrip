package dev.jordond.filmstrip.media.remux

private const val AC3_BITRATE_CODE_SHIFT = 1

private fun ByteArray.u(at: Int): Int = this[at].toInt() and 0xFF

internal fun dac3Of(frame: ByteArray): ByteArray {
  if (frame.size < 8 || frame.u(0) != 0x0B || frame.u(1) != 0x77) malformedRemux("an AC-3 stream with no syncframe")
  val sync = ac3Frame(frame, 0) ?: malformedRemux("an unreadable AC-3 syncframe")
  val fscod = frame.u(4) shr 6
  val bitrateCode = (frame.u(4) and 0x3F) shr AC3_BITRATE_CODE_SHIFT
  val bsid = frame.u(5) shr 3
  val bsmod = frame.u(5) and 7
  val acmod = frame.u(6) shr 5
  val bits =
    (fscod shl 22) or (bsid shl 17) or (bsmod shl 14) or (acmod shl 11) or (sync.lfe shl 10) or (bitrateCode shl 5)
  return byteArrayOf((bits shr 16).toByte(), (bits shr 8).toByte(), bits.toByte())
}

internal fun dec3Of(frame: ByteArray): ByteArray {
  if (frame.size < 8 || frame.u(0) != 0x0B || frame.u(1) != 0x77) malformedRemux("an E-AC-3 stream with no syncframe")
  val sync = eac3Frame(frame, 0) ?: malformedRemux("an unreadable E-AC-3 syncframe")
  val fscod = frame.u(4) shr 6
  val bsid = frame.u(5) shr 3
  val acmod = (frame.u(4) shr 1) and 7
  val rate = (sync.length.toLong() * 8 * sync.rate / sync.samples / 1000).toInt()
  val bits =
    (rate.toLong() shl 27) or
      (fscod.toLong() shl 22) or
      (bsid.toLong() shl 17) or
      (acmod.toLong() shl 9) or
      (sync.lfe.toLong() shl 8)
  return ByteArray(5) { (bits shr (8 * (4 - it))).toByte() }
}
