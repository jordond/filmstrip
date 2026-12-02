package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.color.ChromaFormat
import dev.jordond.filmstrip.color.CodestreamSignal
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.malformed

internal class CodestreamUnit(
  val start: Int,
  val payload: Int,
  val end: Int,
  val obu: Obu?,
)

internal fun ByteView.codestreamUnits(
  codec: CodecKind,
  items: List<Pair<Long, Box>>,
  locations: ItemLocations?,
  idat: Box?,
): List<CodestreamUnit> {
  val av1 = codec == CodecKind.Av1
  val units = mutableListOf<CodestreamUnit>()
  for (configuration in items.map { it.second }.distinctBy { it.start }) {
    units += if (av1) configuredHeaders(configuration) else configuredSps(configuration)
  }
  if (locations == null) return units
  for ((item, configuration) in items.distinctBy { it.first }) {
    val location = locations.location(item) ?: continue
    if (location.external || location.method > 1) continue
    val extent = location.extents.firstOrNull() ?: continue
    val (start, stop) = extentBytes(location, extent, idat)
    units += if (av1) inBandHeaders(start, stop, location.extents.size > 1) else inBandSps(start, stop, configuration)
  }
  return units
}

internal fun ByteView.leadingUnit(
  item: Long,
  configuration: Box,
  parts: MetaParts,
): CodestreamUnit? {
  val codec = if (configuration.type == AV1C) CodecKind.Av1 else CodecKind.Hevc
  val coded = listOf(item to configuration)
  val configured = codestreamUnits(codec, coded, null, null)
  val inBand = codestreamUnits(codec, coded, parts.locations, parts.idat).drop(configured.size)
  return (if (codec == CodecKind.Av1) inBand + configured else configured + inBand).firstOrNull()
}

internal fun ByteView.sizeOf(unit: CodestreamUnit): Size? {
  val payload = bytes.copyOfRange(unit.payload, unit.end)
  if (unit.obu == null) return spsLayout(unescape(payload))?.size
  return sequenceHeaderLayout(payload)?.takeIf { it.reducedStill }?.maxFrame
}

internal fun ByteView.signalOf(unit: CodestreamUnit): CodestreamSignal? {
  val payload = bytes.copyOfRange(unit.payload, unit.end)
  return if (unit.obu == null) spsLayout(unescape(payload))?.signal else sequenceHeaderLayout(payload)?.signal
}

internal fun ByteView.samplesOf(unit: CodestreamUnit): Samples? {
  val payload = bytes.copyOfRange(unit.payload, unit.end)
  if (unit.obu == null) return spsLayout(unescape(payload))?.let { Samples(it.bitDepth, it.chromaFormat) }
  val layout = sequenceHeaderLayout(payload) ?: return null
  return layout.chromaFormat?.let { Samples(layout.bitDepth, it) }
}

internal data class Samples(
  val bitDepth: Int,
  val chromaFormat: Int,
)

private fun ByteView.configuredSps(hvcc: Box): List<CodestreamUnit> {
  val units = mutableListOf<CodestreamUnit>()
  within(hvcc.end).hvccUnits(hvcc.start) { type, unit, end ->
    if (type == SPS_NAL) units += CodestreamUnit(unit - HVCC_LENGTH_BYTES, unit, end, null)
  }
  return units
}

private fun ByteView.configuredHeaders(av1c: Box): List<CodestreamUnit> =
  within(av1c.end).leadingObus(av1c.start + AV1C_FIELDS, av1c.end).sequenceHeaders()

private fun ByteView.inBandSps(
  start: Int,
  stop: Int,
  hvcc: Box,
): List<CodestreamUnit> {
  val lengthBytes = (within(hvcc.end).u8(hvcc.start + LENGTH_SIZE_AT) and 3) + 1
  if (lengthBytes == 3) malformed()
  val data = within(stop)
  val units = mutableListOf<CodestreamUnit>()
  var pos = start
  while (stop - pos >= lengthBytes + 2) {
    val length = data.sized(pos, lengthBytes)
    if (length < 2 || length > stop - pos - lengthBytes) break
    val unit = pos + lengthBytes
    val type = data.u8(unit) ushr 1 and NAL_TYPE_MASK
    if (type < FIRST_NON_VCL) break
    val unitEnd = unit + length.toInt()
    if (type == SPS_NAL) units += CodestreamUnit(pos, unit, unitEnd, null)
    pos = unitEnd
  }
  return units
}

private fun ByteView.inBandHeaders(
  start: Int,
  stop: Int,
  split: Boolean,
): List<CodestreamUnit> {
  val obus = within(stop).leadingObus(start, stop)
  if (split && obus.any { it.sizeBytes == 0 }) malformed()
  return obus.sequenceHeaders()
}

private fun List<Obu>.sequenceHeaders(): List<CodestreamUnit> =
  filter { it.type == SEQUENCE_HEADER }.map { CodestreamUnit(it.start, it.payload, it.end, it) }

private const val LENGTH_SIZE_AT = 21
private const val HVCC_LENGTH_BYTES = 2
private const val FIRST_NON_VCL = 32

private const val AV1C_FIELDS = 4
