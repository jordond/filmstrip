package dev.jordond.filmstrip.media.remux

internal class Box(
  val type: String,
  val start: Int,
  val end: Int,
)

internal class Mp4(
  val bytes: ByteArray,
) {
  fun int(at: Int): Int = (0..3).fold(0) { v, i -> (v shl 8) or (bytes[at + i].toInt() and 0xFF) }

  fun long(at: Int): Long = (0..7).fold(0L) { v, i -> (v shl 8) or (bytes[at + i].toLong() and 0xFF) }

  fun children(box: Box): List<Box> = children(box.start, box.end)

  private fun children(
    start: Int,
    end: Int,
  ): List<Box> {
    val boxes = ArrayList<Box>()
    var at = start
    while (at + 8 <= end) {
      val size = int(at)
      boxes += Box(bytes.decodeToString(at + 4, at + 8), at + 8, at + size)
      at += size
    }
    return boxes
  }

  val root: Box = Box("file", 0, bytes.size)

  fun find(
    from: Box,
    vararg names: String,
  ): Box = names.fold(from) { box, name -> children(box).first { it.type == name } }

  val moov: Box = find(root, "moov")

  val traks: List<Box> = children(moov).filter { it.type == "trak" }

  fun movieDuration(): Long = long(find(moov, "mvhd").start + 24)

  fun handler(trak: Box): String =
    bytes.decodeToString(
      find(trak, "mdia", "hdlr").start + 8,
      find(trak, "mdia", "hdlr").start + 12,
    )

  fun timescale(trak: Box): Int {
    val mdhd = find(trak, "mdia", "mdhd")
    return int(mdhd.start + if (bytes[mdhd.start].toInt() == 1) 20 else 12)
  }

  fun edits(trak: Box): List<Pair<Long, Long>> {
    val elst = find(trak, "edts", "elst")
    val count = int(elst.start + 4)
    return List(count) { long(elst.start + 8 + it * 20) to long(elst.start + 16 + it * 20) }
  }

  fun samples(trak: Box): List<ByteArray> {
    val stbl = find(trak, "mdia", "minf", "stbl")
    val stsz = find(stbl, "stsz")
    val count = int(stsz.start + 8)
    val sizes = IntArray(count) { int(stsz.start + 12 + it * 4) }
    val stsc = find(stbl, "stsc")
    val runs = List(int(stsc.start + 4)) { int(stsc.start + 8 + it * 12) to int(stsc.start + 12 + it * 12) }
    val offsets = chunkOffsets(stbl)
    val out = ArrayList<ByteArray>()
    var sample = 0
    offsets.forEachIndexed { chunk, offset ->
      val per = runs.last { it.first <= chunk + 1 }.second
      var at = offset.toInt()
      repeat(per) {
        out += bytes.copyOfRange(at, at + sizes[sample])
        at += sizes[sample++]
      }
    }
    return out
  }

  private fun chunkOffsets(stbl: Box): List<Long> {
    val wide = children(stbl).any { it.type == "co64" }
    val box = find(stbl, if (wide) "co64" else "stco")
    return List(int(box.start + 4)) {
      if (wide) long(box.start + 8 + it * 8) else int(box.start + 8 + it * 4).toLong() and 0xFFFFFFFFL
    }
  }
}
