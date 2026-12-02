package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size

public object HeifStills {
  public fun still(
    brand: String,
    itemType: String,
    configuration: ByteArray,
    codestream: ByteArray,
    size: Size,
    nclx: CicpTag? = null,
    profile: ByteArray? = null,
    bitDepth: Int = 8,
    thumbnail: HeifThumbnail? = null,
    alpha: HeifAlphaPlane? = null,
  ): ByteArray {
    require(itemType.encodeToByteArray().size == 4) { "An item type is four bytes, not '$itemType'" }
    val properties =
      listOfNotNull(
        fullBox("ispe", int32(size.width) + int32(size.height)),
        fullBox("pixi", byteArrayOf(CHANNELS.toByte()) + ByteArray(CHANNELS) { bitDepth.toByte() }),
        configuration,
        profile?.let { box("colr", "prof".encodeToByteArray() + it) },
        nclx?.let { box("colr", "nclx".encodeToByteArray() + nclxFields(it)) },
      )
    val associations =
      properties.indices.map { index ->
        val essential = if (index == CONFIGURATION_INDEX) ESSENTIAL else 0
        (essential or (index + 1)).toByte()
      }
    val primary = Item(FIRST_ID + if (thumbnail == null) 0 else 1, itemType, codestream, associations.toByteArray())
    if (alpha == null) return heif(brand, properties, listOf(primary), thumbnail)
    val first = properties.size + 1
    val alphaItem =
      Item(primary.id + 1, alpha.itemType, alpha.codestream, alpha.associations(first, first + 1, first + 2, first + 3))
    return heif(
      brand,
      properties + alpha.properties(alpha.size) + alpha.configuration + alpha.auxC(),
      listOf(primary, alphaItem),
      thumbnail,
      alpha.references(alphaItem.id, primary.id),
    )
  }

  public fun grid(
    brand: String,
    itemType: String,
    configuration: ByteArray,
    tile: ByteArray,
    tileSize: Size,
    columns: Int = 2,
    rows: Int = 2,
    size: Size = Size(tileSize.width * columns, tileSize.height * rows),
    nclx: CicpTag? = null,
    bitDepth: Int = 8,
    thumbnail: HeifThumbnail? = null,
    alpha: List<HeifAlphaPlane>? = null,
    images: List<HeifThumbnail>? = null,
    tileExtents: Int = 1,
  ): ByteArray {
    require(images == null || images.size == columns * rows) { "A grid takes one image a tile" }
    require(tileExtents in 1..UShort.MAX_VALUE.toInt()) { "An iloc lists 1 to 65535 extents an item" }
    require(columns in 1..MAX_GRID_SIDE && rows in 1..MAX_GRID_SIDE) { "A grid is 1 to 256 tiles a side" }
    require(alpha == null || alpha.size == columns * rows) { "A grid takes one alpha plane a tile" }
    val width = size.width
    val height = size.height
    val gridData = byteArrayOf(0, 0, (rows - 1).toByte(), (columns - 1).toByte()) + uInt16(width) + uInt16(height)
    val properties =
      listOfNotNull(
        fullBox("ispe", int32(width) + int32(height)),
        fullBox("ispe", int32(tileSize.width) + int32(tileSize.height)),
        fullBox("pixi", byteArrayOf(CHANNELS.toByte()) + ByteArray(CHANNELS) { bitDepth.toByte() }),
        configuration,
        nclx?.let { box("colr", "nclx".encodeToByteArray() + nclxFields(it)) },
      )
    val distinct = images?.distinct().orEmpty()
    val gridProperties = properties.size
    val gridId = FIRST_ID + if (thumbnail == null) 0 else 1
    val gridAssociations = listOfNotNull(1, 3, nclx?.let { 5 }).map { it.toByte() }.toByteArray()
    val tileAssociations = { image: HeifThumbnail? ->
      val configurationIndex = image?.let { gridProperties + 1 + distinct.indexOf(it) } ?: 4
      byteArrayOf(2, 3, (ESSENTIAL or configurationIndex).toByte())
    }
    val tiles =
      List(columns * rows) {
        val image = images?.get(it)
        val data = image?.codestream ?: tile
        Item(gridId + 1 + it, image?.itemType ?: itemType, data, tileAssociations(image), true, tileExtents)
      }
    val dimg = box("dimg", uInt16(gridId) + uInt16(tiles.size) + tiles.joined { uInt16(it.id) })
    val items = listOf(Item(gridId, "grid", gridData, gridAssociations)) + tiles
    val laid = properties + distinct.map { it.configuration }
    if (alpha == null) return heif(brand, laid, items, thumbnail, listOf(dimg))

    val first = laid.size + 1
    val plane = alpha.first()
    val alphaProperties = plane.properties(size) + plane.properties(tileSize) + plane.configuration + plane.auxC()
    val alphaGridId = gridId + tiles.size + 1
    val alphaGridAssociations = byteArrayOf(first.toByte(), (first + 1).toByte(), (first + 5).toByte())
    val alphaGrid = Item(alphaGridId, "grid", gridData, alphaGridAssociations)
    val alphaTileAssociations = plane.associations(first + 2, first + 3, first + 4)
    val alphaTiles =
      alpha.mapIndexed { at, it -> Item(alphaGridId + 1 + at, it.itemType, it.codestream, alphaTileAssociations, true) }
    val alphaDimg = box("dimg", uInt16(alphaGridId) + uInt16(alphaTiles.size) + alphaTiles.joined { uInt16(it.id) })
    return heif(
      brand,
      laid + alphaProperties,
      items + alphaGrid + alphaTiles,
      thumbnail,
      listOf(dimg, alphaDimg) + plane.references(alphaGridId, gridId),
    )
  }

  internal fun box(
    type: String,
    payload: ByteArray,
  ): ByteArray = int32(BOX_HEADER_BYTES + payload.size) + type.encodeToByteArray() + payload

  internal fun heif(
    brand: String,
    primaryProperties: List<ByteArray>,
    items: List<Item>,
    thumbnail: HeifThumbnail?,
    derivations: List<ByteArray> = emptyList(),
  ): ByteArray {
    require(brand.encodeToByteArray().size == 4) { "A brand is four bytes, not '$brand'" }
    val primary = items.first()
    val first = primaryProperties.size + 1
    val thumbnailAssociations = byteArrayOf(first.toByte(), (first + 1).toByte(), (ESSENTIAL or (first + 2)).toByte())
    val thumbnailItem = thumbnail?.let { Item(FIRST_ID, it.itemType, it.codestream, thumbnailAssociations) }
    val thumbnailProperties =
      listOfNotNull(thumbnail).flatMap {
        listOf(
          fullBox("ispe", int32(it.size.width) + int32(it.size.height)),
          fullBox("pixi", byteArrayOf(CHANNELS.toByte()) + ByteArray(CHANNELS) { EIGHT_BITS }),
          it.configuration,
        )
      }
    val all = listOfNotNull(thumbnailItem) + items
    val thmb = thumbnailItem?.let { box("thmb", uInt16(it.id) + uInt16(1) + uInt16(primary.id)) }
    val references = listOfNotNull(thmb) + derivations
    val iref = if (references.isEmpty()) ByteArray(0) else fullBox("iref", references.joined { it })
    val ftyp = box("ftyp", brand.encodeToByteArray() + int32(0) + (brand + "mif1" + "miaf").encodeToByteArray())
    val ipma =
      fullBox(
        "ipma",
        int32(all.size) + all.joined { uInt16(it.id) + byteArrayOf(it.associations.size.toByte()) + it.associations },
      )
    val iprp = box("iprp", box("ipco", (primaryProperties + thumbnailProperties).joined { it }) + ipma)
    val iinf = fullBox("iinf", uInt16(all.size) + all.joined { infe(it.id, it.type, it.hidden) })

    fun meta(dataOffset: Int): ByteArray {
      val offsets = all.runningFold(dataOffset) { offset, item -> offset + item.data.size }
      val locations =
        all.withIndex().toList().joined { (index, item) ->
          val extent = int32(offsets[index]) + int32(item.data.size)
          uInt16(item.id) + uInt16(0) + uInt16(item.extents) + List(item.extents) { extent }.joined { it }
        }
      return fullBox(
        "meta",
        fullBox("hdlr", ByteArray(4) + "pict".encodeToByteArray() + ByteArray(12) + byteArrayOf(0)) +
          fullBox("pitm", uInt16(primary.id)) +
          fullBox("iloc", byteArrayOf(OFFSET_AND_LENGTH_SIZES, 0) + uInt16(all.size) + locations) +
          iinf + iref + iprp,
      )
    }

    val dataOffset = ftyp.size + meta(0).size + BOX_HEADER_BYTES
    return ftyp + meta(dataOffset) + box("mdat", all.joined { it.data })
  }

  internal fun fullBox(
    type: String,
    payload: ByteArray,
    version: Int = 0,
    flags: Int = 0,
  ): ByteArray = box(type, byteArrayOf(version.toByte(), 0, 0, flags.toByte()) + payload)

  private fun infe(
    id: Int,
    itemType: String,
    hidden: Boolean,
  ): ByteArray =
    fullBox(
      "infe",
      uInt16(id) + uInt16(0) + itemType.encodeToByteArray() + byteArrayOf(0),
      version = 2,
      flags = if (hidden) 1 else 0,
    )

  private fun nclxFields(cicp: CicpTag): ByteArray =
    uInt16(cicp.primaries) + uInt16(cicp.transfer) + uInt16(cicp.matrix) +
      byteArrayOf(if (cicp.fullRange) FULL_RANGE_FLAG else 0)

  internal fun int32(value: Int): ByteArray =
    byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte())

  internal fun uInt16(value: Int): ByteArray = byteArrayOf((value ushr 8).toByte(), value.toByte())

  private fun HeifAlphaPlane.associations(vararg indices: Int): ByteArray =
    ByteArray(indices.size) { (if (it == 2) ESSENTIAL or indices[it] else indices[it]).toByte() }

  internal fun HeifAlphaPlane.properties(size: Size): List<ByteArray> =
    listOf(
      fullBox("ispe", int32(size.width) + int32(size.height)),
      fullBox("pixi", byteArrayOf(1, bitDepth.toByte())),
    )

  internal fun HeifAlphaPlane.auxC(): ByteArray {
    val type = if (itemType == "av01") AVIF_ALPHA else HEVC_ALPHA
    return fullBox("auxC", type.encodeToByteArray() + byteArrayOf(0))
  }

  internal fun HeifAlphaPlane.references(
    alpha: Int,
    color: Int,
  ): List<ByteArray> =
    listOfNotNull(
      box("auxl", uInt16(alpha) + uInt16(1) + uInt16(color)),
      box("prem", uInt16(color) + uInt16(1) + uInt16(alpha)).takeIf { premultiplied },
    )

  internal fun <T> List<T>.joined(bytes: (T) -> ByteArray): ByteArray {
    val parts = map(bytes)
    val joined = ByteArray(parts.sumOf { it.size })
    var at = 0
    for (part in parts) {
      part.copyInto(joined, at)
      at += part.size
    }
    return joined
  }

  internal class Item(
    val id: Int,
    val type: String,
    val data: ByteArray,
    val associations: ByteArray,
    val hidden: Boolean = false,
    val extents: Int = 1,
  )

  private const val BOX_HEADER_BYTES = 8
  private const val AVIF_ALPHA = "urn:mpeg:mpegB:cicp:systems:auxiliary:alpha"
  private const val HEVC_ALPHA = "urn:mpeg:hevc:2015:auxid:1"
  private const val FIRST_ID = 1
  internal const val CHANNELS = 3
  internal const val ESSENTIAL = 0x80
  private const val CONFIGURATION_INDEX = 2
  private const val MAX_GRID_SIDE = 256
  private const val EIGHT_BITS: Byte = 8

  private const val OFFSET_AND_LENGTH_SIZES: Byte = 0x44
  private const val FULL_RANGE_FLAG: Byte = 0x80.toByte()
}

public class AvifPicture internal constructor(
  override val name: String,
  override val nclx: CicpTag?,
  override val profile: ByteArray?,
  override val ycbcr: List<Int>,
  private val fullCodestream: String = FULL_CODESTREAM,
  private val limitedCodestream: String = LIMITED_CODESTREAM,
  private val ownCodestream: String? = null,
  private val configuration: String = AV1_CONFIGURATION,
  internal val bitDepth: Int = 8,
) : HeifPicture {
  override fun codestream(): ByteArray =
    (ownCodestream ?: if (nclx?.fullRange == false) limitedCodestream else fullCodestream).hex()

  override fun bytes(thumbnail: HeifThumbnail?): ByteArray =
    HeifStills.still(
      brand = "avif",
      itemType = "av01",
      configuration = HeifStills.box("av1C", configuration.hex()),
      codestream = codestream(),
      size = AVIF_SIZE,
      nclx = nclx,
      profile = profile,
      bitDepth = bitDepth,
      thumbnail = thumbnail,
    )

  override fun gridBytes(thumbnail: HeifThumbnail?): ByteArray =
    HeifStills.grid(
      brand = "avif",
      itemType = "av01",
      configuration = HeifStills.box("av1C", configuration.hex()),
      tile = codestream(),
      tileSize = AVIF_SIZE,
      nclx = nclx,
      bitDepth = bitDepth,
      thumbnail = thumbnail,
    )

  override fun thumbnail(): HeifThumbnail =
    HeifThumbnail("av01", HeifStills.box("av1C", configuration.hex()), codestream(), AVIF_SIZE)

  override fun toString(): String = name

  internal companion object {
    val AVIF_SIZE = Size(8, 8)

    const val FULL_CODESTREAM = "0a051808bf6c42320c10000002dd90816283ea9354"
    const val LIMITED_CODESTREAM = "0a051808bf6c02320c10000002dd90816283ea9354"
    const val AV1_CONFIGURATION = "81000c00"

    const val BT709_LIMITED_CODESTREAM = "0a081808bfec80868082320c10000002dd90816283ea9354"
    const val IDENTITY_444_CODESTREAM = "0a053808bfec90320d100000062b9092e03662d8fc33"
    const val IDENTITY_444_CONFIGURATION = "81200000"
  }
}

internal fun String.hex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
