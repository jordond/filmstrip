package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PictureContainer
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.deferring
import dev.jordond.filmstrip.picture.container
import dev.jordond.filmstrip.picture.jpegExtentOf

/**
 * Why the AVIF or HEIC [bytes] cannot be drawn when a coded item's data holds a picture of another size than the item
 * declares, or null when every coded item that reads agrees with its declaration.
 *
 * Every coded item the picture is drawn from is checked, in this order, and the first that differs is the one named.
 * The primary item comes first, or each tile of its `grid` or input of its `iovl`, then the alpha item [heifAlpha]
 * takes, or each of its tiles or inputs.
 *
 * The declared size is the last `ispe` the item lists, ahead of any `clap`, turn or mirror. The size the data holds is
 * read per codec.
 * - HEVC: the luma size of the sequence parameter set a decoder reads first, less its conformance window.
 * - AV1: the largest frame of the sequence header a decoder reads first, when it sets `reduced_still_picture_header`.
 * A header without that flag is not checked, since a frame header may then state a smaller size.
 * - JPEG: the first start of frame segment of the item's data.
 *
 * Bytes that are not an AVIF or HEIC give null, and so does a file that is truncated or malformed. So does a picture
 * whose `grid` or `iovl`, or its alpha item's, [heifPrimaryGrid] or [heifPrimaryOverlay] would refuse or not read,
 * which is reported with that reason instead. An item with no `ispe`, one of another type and one whose configuration
 * or data does not read as far as its size is passed over, so decoding it is what refuses it.
 */
@InternalFilmstripApi
public fun heifCodedSizeRefusal(bytes: ByteArray): String? {
  val picture = ByteView(bytes, bytes.size)
  if (picture.container() != PictureContainer.Heif) return null
  return deferring { picture.codedSizeRefusal() }
}

private fun ByteView.codedSizeRefusal(): String? {
  val parts = metaParts() ?: return null
  val heif = within(parts.meta.end)
  val primary = parts.primary ?: return null
  val types = parts.iinf?.let { heif.within(it.end).itemTypes(it) }.orEmpty()
  val references = parts.iref?.let { heif.within(it.end).references(it).toList() }.orEmpty()
  val drawn = listOfNotNull(primary, heif.alphaItemOf(primary, references, parts))
  val coded =
    drawn
      .flatMap { item ->
        when (types[item]) {
          GRID -> {
            (parts.iref?.let { grid(item, it, parts) } as? HeifGridRead.Read)?.grid?.tiles ?: return null
          }
          IOVL -> {
            (parts.iref?.let { overlay(item, it, parts, types) } as? HeifOverlayRead.Read)?.inputs()
              ?: return null
          }
          else -> {
            listOf(item)
          }
        }
      }.distinct()
  val listings = heif.heifListings(parts.ipmas, coded.toSet(), parts.properties)
  for (item in coded) {
    val declared = listings[item]?.let { listing -> deferring { heif.heifFrameOf(listing) } } ?: continue
    val held = deferring { codedSize(item, types[item], parts) } ?: continue
    if (held != declared) return codedSizeReason(item, declared, held)
  }
  return null
}

// The size the data of [item] holds, read as heifCodedSizeRefusal says for an item of [type], or null when it gives
// none.
private fun ByteView.codedSize(
  item: Long,
  type: Int?,
  parts: MetaParts,
): Size? {
  if (type == JPEG) return sampleOf(parts.locations ?: return null, parts.idat, item)?.let(::jpegExtentOf)
  val heif = within(parts.meta.end)
  val configuration = heif.configurationOf(item, codecOf(type), parts.ipmas, parts.properties) ?: return null
  return leadingUnit(item, configuration, parts)?.let { sizeOf(it) }
}

private fun HeifOverlayRead.Read.inputs(): List<Long> = overlay.inputs.map { it.item }

private fun codedSizeReason(
  item: Long,
  declared: Size,
  held: Size,
): String =
  "The overlay image's coded image $item is declared as ${declared.width}x${declared.height} but its data holds " +
    "${held.width}x${held.height}, so this overlay picture cannot be drawn."
