package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.color.ChromaFormat
import dev.jordond.filmstrip.color.CodestreamSignal
import dev.jordond.filmstrip.color.IDENTITY_MATRIX
import dev.jordond.filmstrip.picture.bytes.BitWriter
import dev.jordond.filmstrip.picture.bytes.malformed

internal fun spsStating(
  nal: ByteArray,
  target: CodestreamSignal,
): ByteArray? {
  val rbsp = unescape(nal)
  val layout = spsLayout(rbsp) ?: return null
  if (target.matrix == IDENTITY_MATRIX && layout.chromaFormat != ChromaFormat.YUV444) return null
  if (layout.signal == target) return nal
  val stop = stopBit(rbsp)
  val resumeAt = if (layout.signalType < 0) layout.vuiFlag + 1 else layout.signalTypeEnd
  if (stop < resumeAt) return null
  val out = BitWriter(rbsp.size + MINIMAL_VUI_BYTES)
  if (layout.signalType < 0) {
    out.copy(rbsp, 0, layout.vuiFlag)
    out.write(1, 1)
    out.write(2, 0)
    out.signalType(UNSPECIFIED_VIDEO_FORMAT, target)
    out.write(FLAGS_AFTER_SIGNAL_TYPE, 0)
  } else {
    out.copy(rbsp, 0, layout.signalType)
    out.signalType(layout.videoFormat ?: UNSPECIFIED_VIDEO_FORMAT, target)
  }
  out.copy(rbsp, resumeAt, stop + 1)
  val rewritten = withEmulationPrevention(out.aligned())
  val check = spsLayout(unescape(rewritten)) ?: return null
  val signalTypeAt = if (layout.signalType < 0) layout.vuiFlag + MINIMAL_VUI_LEAD else layout.signalType
  val readsBack = check.signal == target && check.vuiFlag == layout.vuiFlag && check.signalType == signalTypeAt
  return if (readsBack) rewritten else null
}

private fun BitWriter.signalType(
  videoFormat: Int,
  target: CodestreamSignal,
) {
  write(1, 1)
  write(3, videoFormat)
  write(1, if (target.fullRange == true) 1 else 0)
  write(1, 1)
  write(8, target.primaries ?: malformed())
  write(8, target.transfer ?: malformed())
  write(8, target.matrix ?: malformed())
}

private fun stopBit(rbsp: ByteArray): Long {
  for (at in rbsp.indices.reversed()) {
    val byte = rbsp[at].toInt() and 0xFF
    if (byte != 0) return at * 8L + 7 - byte.countTrailingZeroBits()
  }
  return -1
}

internal fun withEmulationPrevention(rbsp: ByteArray): ByteArray {
  val out = ByteArray(rbsp.size + rbsp.size / 2 + 1)
  var size = 0
  var zeros = 0
  for (byte in rbsp) {
    val value = byte.toInt() and 0xFF
    if (zeros >= 2 && value <= 3) {
      out[size++] = 3
      zeros = 0
    }
    out[size++] = byte
    zeros = if (value == 0) zeros + 1 else 0
  }
  return out.copyOf(size)
}

private const val UNSPECIFIED_VIDEO_FORMAT = 5

private const val MINIMAL_VUI_LEAD = 3

private const val FLAGS_AFTER_SIGNAL_TYPE = 7

private const val MINIMAL_VUI_BYTES = 6
