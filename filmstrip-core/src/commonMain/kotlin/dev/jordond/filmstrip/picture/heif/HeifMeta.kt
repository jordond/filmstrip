package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.deferring
import dev.jordond.filmstrip.picture.bytes.fourcc

internal class MetaParts(
  private val file: ByteView,
  private val lenient: Boolean,
  val meta: Box,
  val pitm: Box?,
  val iinf: Box?,
  val ipco: Box?,
  val ipmas: List<Box>,
  val pastCap: Boolean,
  val iloc: Box?,
  val idat: Box?,
  val iref: Box?,
) {
  val primary: Long? by lazy {
    pitm?.let { box -> file.within(box.end).let { it.itemId(box.start + 4, it.u8(box.start)) } }
  }

  val locations: ItemLocations? by lazy { iloc?.let { file.itemLocations(it) } }

  val properties: List<Box> by lazy {
    val box = ipco ?: return@lazy emptyList()
    val view = file.within(box.end)
    val walk = if (lenient) view.parsing(box.start, box.end) else view.boxes(box.start, box.end)
    walk.take(MAX_PROPERTY_INDEX).toList()
  }
}

internal fun ByteView.metaParts(lenient: Boolean = false): MetaParts? {
  fun ByteView.walk(
    start: Int,
    end: Int,
  ): Sequence<Box> = if (lenient) parsing(start, end) else boxes(start, end)

  val meta = walk(0, end).firstOrNull { it.type == META } ?: return null
  val heif = within(meta.end)
  var pitm: Box? = null
  var iinf: Box? = null
  var ipco: Box? = null
  var iloc: Box? = null
  var idat: Box? = null
  var iref: Box? = null
  val ipmas = mutableListOf<Box>()
  var pastCap = false
  var firstIprp = true
  for (box in heif.walk(meta.start + 4, meta.end)) {
    when (box.type) {
      PITM -> {
        pitm = pitm ?: box
      }
      IINF -> {
        iinf = iinf ?: box
      }
      ILOC -> {
        iloc = iloc ?: box
      }
      IDAT -> {
        idat = idat ?: box
      }
      IREF -> {
        iref = iref ?: box
      }
      IPRP -> {
        if (!firstIprp) continue
        firstIprp = false
        for (child in heif.within(box.end).walk(box.start, box.end)) {
          when {
            child.type == IPCO -> ipco = ipco ?: child
            child.type != IPMA -> Unit
            ipmas.size < MAX_LISTED_BOXES -> ipmas += child
            else -> pastCap = true
          }
        }
      }
    }
  }
  return MetaParts(this, lenient, meta, pitm, iinf, ipco, ipmas, pastCap, iloc, idat, iref)
}

internal fun ByteView.parsing(
  start: Int,
  end: Int,
): Sequence<Box> =
  sequence {
    val walk = boxes(start, end).iterator()
    while (true) yield(deferring { if (walk.hasNext()) walk.next() else null } ?: break)
  }

internal const val MAX_LISTED_BOXES = 1024

internal const val MAX_PROPERTY_INDEX = 0x7FFF

internal val META = fourcc("meta")
internal val IPRP = fourcc("iprp")
internal val IPCO = fourcc("ipco")
private val PITM = fourcc("pitm")
private val IINF = fourcc("iinf")
private val IREF = fourcc("iref")
private val IPMA = fourcc("ipma")
