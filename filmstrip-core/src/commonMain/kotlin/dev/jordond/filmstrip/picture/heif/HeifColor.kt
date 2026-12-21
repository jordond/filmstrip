package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.color.ChromaFormat
import dev.jordond.filmstrip.color.Cicp
import dev.jordond.filmstrip.color.CodestreamSignal
import dev.jordond.filmstrip.color.Icc
import dev.jordond.filmstrip.color.YcbcrCoding
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.picture.EmbeddedColor
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.deferring
import dev.jordond.filmstrip.picture.bytes.fourcc
import dev.jordond.filmstrip.picture.bytes.malformed
import dev.jordond.filmstrip.picture.iccDescription

internal fun heifColor(file: ByteView): EmbeddedColor? = heifPrimary(file)?.color()

internal fun heifYcbcrCoding(file: ByteView): YcbcrCoding? {
  val primary = heifPrimary(file) ?: return null
  val nclx = primary.nclx()
  val codec = primary.codec()
  if (nclx == null && codec == CodecKind.Other) return null
  return primary.ycbcrCoding(file, codec, nclx, primary.signal(codec, file))
}

private fun HeifPrimary.ycbcrCoding(
  file: ByteView,
  codec: CodecKind,
  nclx: Cicp?,
  codestream: CodestreamSignal?,
): YcbcrCoding {
  val samples = samples(codec, file)
  if (nclx != null) {
    return YcbcrCoding(
      nclx.matrix,
      nclx.fullRange,
      codec,
      codestream,
      fromNclx = true,
      bitDepth = samples?.bitDepth,
      chromaFormat = samples?.chromaFormat,
      primaries = nclx.primaries,
      transfer = nclx.transfer,
    )
  }
  return YcbcrCoding(
    codestream?.matrix ?: UNSPECIFIED,
    codestream?.fullRange ?: false,
    codec,
    codestream,
    fromNclx = false,
    bitDepth = samples?.bitDepth,
    chromaFormat = samples?.chromaFormat,
    primaries = codestream?.primaries ?: UNSPECIFIED,
    transfer = codestream?.transfer ?: UNSPECIFIED,
  )
}

internal class CodedItems(
  val codec: CodecKind,
  val nclx: Cicp?,
  val codestream: CodestreamSignal?,
  val items: List<Pair<Long, Box>>,
  val locations: ItemLocations?,
  val idat: Box?,
  coding: () -> YcbcrCoding,
  nclxBoxes: () -> List<Box> = { emptyList() },
) {
  val coding: YcbcrCoding by lazy(coding)
  val nclxBoxes: List<Box> by lazy(nclxBoxes)
}

internal fun heifCodedItems(file: ByteView): CodedItems? {
  val primary = heifPrimary(file) ?: return null
  val codec = primary.codec().takeIf { it == CodecKind.Hevc || it == CodecKind.Av1 } ?: return null
  val locations = primary.locations(file)
  val signal = primary.signal(codec, file)
  val nclx = primary.nclx()
  val coding = { primary.ycbcrCoding(file, codec, nclx, signal) }
  val configurations = primary.configurations(codec)
  return CodedItems(codec, nclx, signal, configurations, locations, primary.idat, coding, primary::nclxProperties)
}

internal fun heifOrientation(file: ByteView): PictureOrientation =
  heifPrimary(file)?.orientation() ?: PictureOrientation.Normal

internal fun heifExtent(file: ByteView): Size? = heifPrimary(file)?.extent()

internal fun heifFrame(file: ByteView): Size? = heifPrimary(file)?.frame()

internal fun heifCrop(file: ByteView): PictureCrop? = heifPrimary(file)?.crop()

internal fun heifTiled(file: ByteView): Boolean =
  heifPrimary(file)?.let { it.tiles.isNotEmpty() || it.derived() } == true

private fun heifPrimary(file: ByteView): HeifPrimary? {
  val parts = file.metaParts() ?: return null
  val heif = file.within(parts.meta.end)
  val primary = parts.primary ?: return null
  if (parts.ipco == null) return null
  val ipmas = parts.ipmas
  if (ipmas.isEmpty()) return null
  val iref = parts.iref
  val listed = parts.properties
  val kinds = heif.propertyKinds(listed)
  val tiles = iref?.let { heif.within(it.end).tilesOf(primary, it) } ?: LongArray(0)
  val found = FirstProperties(tiles)
  for (ipma in ipmas) heif.within(ipma.end).recordProperties(ipma, primary, kinds, found)
  return HeifPrimary(heif, primary, tiles, listed, found, ipmas, parts.iinf, parts.iloc, parts.idat)
}

private class HeifPrimary(
  private val heif: ByteView,
  private val primary: Long,
  val tiles: LongArray,
  private val properties: List<Box>,
  private val found: FirstProperties,
  private val ipmas: List<Box>,
  private val iinf: Box?,
  private val iloc: Box?,
  val idat: Box?,
) {
  private var located: ItemLocations? = null

  fun locations(file: ByteView): ItemLocations? = located ?: iloc?.let { file.itemLocations(it) }?.also { located = it }

  fun color(): EmbeddedColor {
    val profile = { index: Int -> property(index)?.let { box -> deferring { heif.profileOf(box) } } }
    val nclx = { index: Int -> property(index)?.let { box -> deferring { heif.nclxOf(box) } } }
    val descriptions =
      listOfNotNull(
        profile(found.primary[PropertyKind.PROFILE]),
        nclx(found.primary[PropertyKind.NCLX]),
        profile(found.firstTile(tiles, PropertyKind.PROFILE)),
        nclx(found.firstTile(tiles, PropertyKind.NCLX)),
      )
    val channels =
      listOf(
        found.primary[PropertyKind.PIXI] to PropertyKind.PIXI,
        found.primary[PropertyKind.CODEC] to PropertyKind.CODEC,
        found.firstTile(tiles, PropertyKind.PIXI) to PropertyKind.PIXI,
        found.firstTile(tiles, PropertyKind.CODEC) to PropertyKind.CODEC,
      ).firstNotNullOfOrNull { (index, kind) ->
        property(index)?.let { box -> deferring { heif.channelsOf(box, kind) } }
      }
    return EmbeddedColor(descriptions, channels)
  }

  fun nclx(): Cicp? = color().descriptions.firstNotNullOfOrNull { it as? Cicp }

  fun orientation(): PictureOrientation =
    listing()?.let { heif.heifTransformsOf(it.asSequence()).orientation } ?: PictureOrientation.Normal

  fun extent(): Size? = listing()?.let { heif.heifExtentOf(it) }

  fun frame(): Size? = listing()?.let { heif.heifFrameOf(it) }

  fun crop(): PictureCrop? = listing()?.takeIf { boxes -> boxes.any { it.type == CLAP } }?.let { heif.heifCropOf(it) }

  private fun listing(): List<Box>? = heif.heifListing(ipmas, primary, properties)

  fun derived(): Boolean = iinf?.let { heif.within(it.end).itemTypes(it)[primary] } in DERIVED_TYPES

  fun nclxProperties(): List<Box> =
    associatedProperties().sorted().mapNotNull { property(it) }.filter { box ->
      box.type == COLR && heif.within(box.end).u32(box.start).toInt() == NCLX_TYPE && heif.nclxOf(box) != null
    }

  fun associatedProperties(): Set<Int> {
    val items = tiles.toHashSet().apply { add(primary) }
    return buildSet {
      for (ipma in ipmas) {
        heif.within(ipma.end).forEachAssociation(ipma) { item, index -> if (item in items) add(index) }
      }
      remove(0)
    }
  }

  fun signal(
    codec: CodecKind,
    file: ByteView,
  ): CodestreamSignal? =
    when (codec) {
      CodecKind.Hevc -> firstSps(file)?.signal
      CodecKind.Av1 -> sequenceHeader(file)?.signal
      CodecKind.H264,
      CodecKind.Vp8,
      CodecKind.Vp9,
      CodecKind.Aac,
      CodecKind.Opus,
      CodecKind.Vorbis,
      CodecKind.Flac,
      CodecKind.Mp3,
      CodecKind.Pcm,
      CodecKind.Other,
      -> null
    }

  fun codec(): CodecKind {
    val types = iinf?.let { deferring { heif.within(it.end).itemTypes(it) } } ?: return CodecKind.Other
    val own = codecOf(types[primary])
    if (own != CodecKind.Other || tiles.isEmpty()) return own
    return codecOf(types[tiles.first()])
  }

  private fun firstSps(file: ByteView): SpsLayout? {
    val (item, index) = codecProperties().firstOrNull { it.second != 0 } ?: return null
    val configuration = deferring { property(index) }?.takeIf { it.type == HVCC } ?: return null
    val hvcc = heif.within(configuration.end)
    hvccSpsLayout(hvcc, configuration.start)?.let { return it }
    val holdsNone =
      deferring {
        hvcc.hvccUnits(configuration.start) { type, _, _ -> if (type == SPS_NAL) return@deferring false }
        true
      }
    if (holdsNone != true) return null
    val inBand =
      deferring { file.codestreamUnits(CodecKind.Hevc, listOf(item to configuration), locations(file), idat) }
    return inBand?.firstOrNull()?.let { spsLayout(unescape(file.bytes.copyOfRange(it.payload, it.end))) }
  }

  fun samples(
    codec: CodecKind,
    file: ByteView,
  ): Samples? {
    if (codec != CodecKind.Hevc && codec != CodecKind.Av1) return null
    val items = configurations(codec)
    val units = deferring { file.codestreamUnits(codec, items, locations(file), idat) }
    if (units.isNullOrEmpty()) return null
    val stated = units.map { file.samplesOf(it) ?: return null }
    val configured = items.map { it.second }.distinctBy { it.start }.map { configured(it) ?: return null }
    return (stated + configured).distinct().singleOrNull()
  }

  private fun configured(configuration: Box): Samples? {
    val box = heif.within(configuration.end)
    return deferring {
      if (configuration.type == AV1C) {
        av1Samples(box.u8(configuration.start + AV1C_SAMPLES))
      } else {
        Samples(
          (box.u8(configuration.start + HEVC_LUMA_DEPTH) and HEVC_DEPTH_MASK) + EIGHT_BITS,
          box.u8(configuration.start + HEVC_CHROMA_FORMAT) and HEVC_CHROMA_MASK,
        )
      }
    }
  }

  private fun sequenceHeader(file: ByteView): SequenceHeaderLayout? {
    val (item, index) = codecProperties().firstOrNull { it.second != 0 } ?: return null
    val configuration = deferring { property(index) }?.takeIf { it.type == AV1C } ?: return null
    val inBand =
      deferring {
        val extent = locations(file)?.let { file.firstExtent(it, idat, item) }
        extent?.let { (start, stop) -> file.sequenceHeaderLayouts(start, stop) }.orEmpty()
      } ?: return null
    if (inBand.isNotEmpty()) return inBand.first()
    return deferring { heif.sequenceHeaderLayouts(configuration.start + 4, configuration.end).firstOrNull() }
  }

  fun configurations(codec: CodecKind): List<Pair<Long, Box>> {
    val type = if (codec == CodecKind.Hevc) HVCC else AV1C
    return codecProperties().mapNotNull { (item, index) ->
      property(index)?.takeIf { it.type == type }?.let { item to it }
    }
  }

  private fun codecProperties(): List<Pair<Long, Int>> =
    listOf(primary to found.primary[PropertyKind.CODEC]) + tiles.map { it to found.ofTile(it, PropertyKind.CODEC) }

  private fun property(index: Int): Box? = if (index == 0) null else properties.getOrElse(index - 1) { malformed() }
}

private fun av1Samples(fields: Int): Samples? {
  val depth = av1BitDepth(fields and AV1C_HIGH_BITDEPTH != 0, fields and AV1C_TWELVE_BIT != 0)
  val x = fields and AV1C_SUBSAMPLING_X != 0
  val y = fields and AV1C_SUBSAMPLING_Y != 0
  return av1ChromaFormat(fields and AV1_MONOCHROME != 0, x, y)?.let { Samples(depth, it) }
}

private fun ByteView.profileOf(colr: Box): Icc? = iccDescription(within(colr.end).profile(colr.start + 4, colr.end))

private fun ByteView.nclxOf(colr: Box): Cicp? {
  val box = within(colr.end)
  val body = colr.start + 4
  val fullRange = box.u8(body + 6) and FULL_RANGE_FLAG != 0
  return Cicp(box.u16(body), box.u16(body + 2), box.u16(body + 4), fullRange)
}

private fun ByteView.channelsOf(
  property: Box,
  kind: Int,
): Int {
  val box = within(property.end)
  return when {
    kind == PropertyKind.PIXI -> box.u8(property.start + 4)
    property.type == AV1C -> if (box.u8(property.start + 2) and AV1_MONOCHROME != 0) 1 else 3
    else -> if (box.u8(property.start + HEVC_CHROMA_FORMAT) and HEVC_CHROMA_MASK == ChromaFormat.MONOCHROME) 1 else 3
  }
}

private fun ByteView.propertyKinds(properties: List<Box>): ByteArray {
  val kinds = ByteArray(MAX_PROPERTY_INDEX + 1) { PropertyKind.NONE.toByte() }
  for ((offset, property) in properties.withIndex()) {
    val kind =
      when (property.type) {
        COLR -> {
          when (deferring { within(property.end).u32(property.start).toInt() }) {
            PROF, RICC -> PropertyKind.PROFILE
            NCLX_TYPE -> if (deferring { nclxOf(property) } != null) PropertyKind.NCLX else PropertyKind.NONE
            else -> PropertyKind.NONE
          }
        }
        PIXI_TYPE -> {
          PropertyKind.PIXI
        }
        AV1C, HVCC -> {
          PropertyKind.CODEC
        }
        else -> {
          PropertyKind.NONE
        }
      }
    kinds[offset + 1] = kind.toByte()
  }
  return kinds
}

internal val COLR = fourcc("colr")
internal val PROF = fourcc("prof")
internal val RICC = fourcc("rICC")
internal val NCLX_TYPE = fourcc("nclx")
private val PIXI_TYPE = fourcc("pixi")
private val DERIVED_TYPES = setOf(GRID, IOVL)
internal val AV1C = fourcc("av1C")
internal val HVCC = fourcc("hvcC")

private const val UNSPECIFIED = 2
private const val FULL_RANGE_FLAG = 0x80
private const val AV1_MONOCHROME = 0x10
private const val HEVC_CHROMA_FORMAT = 16

private const val HEVC_LUMA_DEPTH = 17
private const val HEVC_CHROMA_MASK = 3
private const val HEVC_DEPTH_MASK = 7
private const val AV1C_SAMPLES = 2
private const val AV1C_HIGH_BITDEPTH = 0x40
private const val AV1C_TWELVE_BIT = 0x20
private const val AV1C_SUBSAMPLING_X = 0x08
private const val AV1C_SUBSAMPLING_Y = 0x04
private const val EIGHT_BITS = 8
