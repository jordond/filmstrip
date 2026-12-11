package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.remux.forEachAnnexBUnit
import dev.jordond.filmstrip.media.remux.splitAnnexB
import dev.jordond.filmstrip.picture.heif.spsLayout
import dev.jordond.filmstrip.picture.heif.unescape

/**
 * The units of layer 0 in [annexB], an HEVC stream, parameter sets or one sample, which is the picture on its own.
 *
 * A stream with no upper layer comes back as the same instance.
 */
@InternalFilmstripApi
public fun hevcBaseLayer(annexB: ByteArray): ByteArray {
  var layered = false
  forEachHevcUnit(annexB) { _, _, _, layer -> if (layer > 0) layered = true }
  if (!layered) return annexB
  return picked(annexB) { _, layer -> layer == 0 }
}

/**
 * The slices of layer 1 in [annexB], one HEVC sample, rewritten as a stream of layer 0, or null when it has none.
 *
 * A decoder given the sets of [hevcAlphaSets] reads them as ordinary pictures, whose luma is the alpha of the frame.
 */
@InternalFilmstripApi
public fun hevcAlphaLayer(annexB: ByteArray): ByteArray? =
  picked(annexB) { type, layer -> layer == ALPHA_LAYER && type < VPS }.takeIf { it.isNotEmpty() }

/**
 * The parameter sets that decode the slices of [hevcAlphaLayer], from [csd], the Annex B sets of an HEVC track.
 *
 * Null unless [csd] describes its second layer as alpha that runs from 0 to 255, and that layer is 8-bit and the size
 * of the picture.
 */
@InternalFilmstripApi
public fun hevcAlphaSets(csd: ByteArray): ByteArray? {
  val units = hevcUnits(csd)
  if (!units.saysFullRangeAlpha()) return null
  val vps = units.filter { it.type == VPS && it.layer == 0 }.ifEmpty { return null }
  val sps = units.filter { it.type == SPS && it.layer == ALPHA_LAYER }.ifEmpty { return null }
  val pps = units.filter { it.type == PPS && it.layer == ALPHA_LAYER }.ifEmpty { return null }
  val base = units.firstOrNull { it.type == SPS && it.layer == 0 } ?: return null
  val size = spsLayout(unescape(base.bytes))?.size ?: return null
  val sets = (sps + pps).map { it.onBaseLayer() }
  val readable =
    sets.take(sps.size).all { set ->
      val layout = spsLayout(unescape(set))
      layout != null && layout.bitDepth == ALPHA_BITS && layout.size == size
    }
  return if (readable) joined(vps.map { it.bytes } + sets) else null
}

/**
 * Whether [payload], the alpha of one frame from [hevcAlphaLayer], decodes without an earlier frame.
 *
 * An empty payload gives false.
 */
@InternalFilmstripApi
public fun hevcAlphaIsKey(payload: ByteArray): Boolean {
  forEachHevcUnit(payload) { _, _, type, _ -> if (type < VPS) return type in KEY_SLICES }
  return false
}

private inline fun forEachHevcUnit(
  annexB: ByteArray,
  visit: (start: Int, end: Int, type: Int, layer: Int) -> Unit,
) {
  forEachAnnexBUnit(annexB) { start, end ->
    if (end - start >= UNIT_HEADER) visit(start, end, unitType(annexB, start), unitLayer(annexB, start))
  }
}

private inline fun picked(
  annexB: ByteArray,
  keep: (type: Int, layer: Int) -> Boolean,
): ByteArray {
  var size = 0
  forEachHevcUnit(annexB) { start, end, type, layer -> if (keep(type, layer)) size += START_CODE + end - start }
  val out = ByteArray(size)
  var at = 0
  forEachHevcUnit(annexB) { start, end, type, layer ->
    if (keep(type, layer)) {
      out[at + START_CODE - 1] = 1
      annexB.copyInto(out, at + START_CODE, start, end)
      moveToBaseLayer(out, at + START_CODE)
      at += START_CODE + end - start
    }
  }
  return out
}

private fun unitType(
  bytes: ByteArray,
  at: Int,
): Int = (bytes[at].toInt() shr 1) and 0x3F

private fun unitLayer(
  bytes: ByteArray,
  at: Int,
): Int = ((bytes[at].toInt() and 1) shl 5) or ((bytes[at + 1].toInt() and 0xFF) shr 3)

private fun moveToBaseLayer(
  bytes: ByteArray,
  at: Int,
) {
  bytes[at] = (bytes[at].toInt() and 0xFE).toByte()
  bytes[at + 1] = (bytes[at + 1].toInt() and 0x07).toByte()
}

private class HevcUnit(
  val bytes: ByteArray,
) {
  val type: Int = unitType(bytes, 0)
  val layer: Int = unitLayer(bytes, 0)

  fun onBaseLayer(): ByteArray = bytes.copyOf().also { moveToBaseLayer(it, 0) }
}

private fun hevcUnits(annexB: ByteArray): List<HevcUnit> =
  splitAnnexB(annexB)
    .filter { it.end - it.start >= UNIT_HEADER }
    .map { HevcUnit(annexB.copyOfRange(it.start, it.end)) }

private fun joined(units: List<ByteArray>): ByteArray {
  val out = ByteArray(units.sumOf { START_CODE + it.size })
  var at = 0
  for (unit in units) {
    out[at + START_CODE - 1] = 1
    unit.copyInto(out, at + START_CODE)
    at += START_CODE + unit.size
  }
  return out
}

private fun List<HevcUnit>.saysFullRangeAlpha(): Boolean {
  val messages = filter { it.type == PREFIX_SEI }.flatMap { alphaMessages(unescape(it.bytes)) }
  return messages.isNotEmpty() && messages.all { it }
}

private fun alphaMessages(sei: ByteArray): List<Boolean> {
  val messages = mutableListOf<Boolean>()
  var at = UNIT_HEADER

  fun number(): Int {
    var value = 0
    while (at < sei.size) {
      val byte = sei[at++].toInt() and 0xFF
      value += byte
      if (byte != 0xFF) break
    }
    return value
  }
  while (at + 2 < sei.size) {
    val type = number()
    val size = number()
    if (size > sei.size - at) break
    if (type == ALPHA_MESSAGE) messages += isFullRangeAlpha(sei.copyOfRange(at, at + size))
    at += size
  }
  return messages
}

private fun isFullRangeAlpha(message: ByteArray): Boolean {
  if (message.size < ALPHA_MESSAGE_BYTES) return false
  val bits = (0 until ALPHA_MESSAGE_BYTES).fold(0) { value, it -> (value shl 8) or (message[it].toInt() and 0xFF) }
  val cancelled = bits < 0
  val depth = ((bits ushr 25) and 0x7) + 8
  val transparent = (bits ushr 16) and 0x1FF
  val opaque = (bits ushr 7) and 0x1FF
  return !cancelled && depth == ALPHA_BITS && transparent == 0 && opaque == 0xFF
}

private const val UNIT_HEADER = 2
private const val START_CODE = 4
private const val VPS = 32
private const val SPS = 33
private const val PPS = 34
private const val PREFIX_SEI = 39
private const val ALPHA_LAYER = 1
private const val ALPHA_BITS = 8
private const val ALPHA_MESSAGE = 165
private const val ALPHA_MESSAGE_BYTES = 4
private val KEY_SLICES = 16..21
