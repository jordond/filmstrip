package dev.jordond.filmstrip.picture.png

internal fun inflateZlib(
  bytes: ByteArray,
  start: Int,
  end: Int,
  limit: Int,
  sizePrefixed: Boolean = false,
): ByteArray? =
  try {
    val stream = ZlibStream(bytes, minOf(end, bytes.size))
    stream.checkHeader(start)
    val buffer = ByteArray(minOf(INITIAL_CAPACITY, limit))
    val reader = Inflater(stream, start + 2, buffer, limit, sizePrefixed = sizePrefixed)
    val output = reader.inflate()
    if (stream.u32(reader.position) != reader.adler) broken()
    output
  } catch (_: BrokenStream) {
    null
  }

internal fun inflatePngImage(
  bytes: ByteArray,
  chunkEnds: IntArray,
  imageSize: Int,
): ByteArray? {
  val reads = LibpngReads(readEndsOf(chunkEnds), imageSize)
  val stream = ZlibStream(bytes, bytes.size, reads)
  val image = ByteArray(imageSize)
  val inflater = Inflater(stream, 2, image, imageSize, exact = true, reads = reads)
  val accepted =
    try {
      stream.checkHeader(0)
      inflater.inflate()
      stream.u32(inflater.position) == inflater.adler || reads.checking
    } catch (_: BrokenStream) {
      reads.checking
    } catch (stopped: ReadStopped) {
      stopped.accepted
    }
  return image.takeIf { accepted }
}

private fun ZlibStream.checkHeader(start: Int) {
  val method = u8(start)
  val flags = u8(start + 1)
  val presetDictionary = flags and 0x20 != 0
  if (method and 0x0F != 8 || method shr 4 > 7 || ((method shl 8) or flags) % 31 != 0 || presetDictionary) broken()
}

private fun readEndsOf(chunkEnds: IntArray): IntArray {
  val ends = mutableListOf<Int>()
  var start = 0
  for (end in chunkEnds) {
    var at = start
    while (at < end) {
      at = minOf(at + LIBPNG_IDAT_READ_SIZE, end)
      ends += at
    }
    start = end
  }
  return ends.toIntArray()
}

internal class LibpngReads(
  private val readEnds: IntArray,
  private val imageSize: Int,
) {
  private var read = 0
  private var phase = ROWS
  private var writtenInCall = 0
  private var written = false

  val checking: Boolean get() = phase == CHECKING

  val quietEnd: Int get() = if (read < readEnds.size) readEnds[read] else 0

  fun pull(at: Int) {
    if (read < readEnds.size && at < readEnds[read]) return
    when (phase) {
      ROWS -> {
        nextRead()
      }
      LAST -> {
        phase = CHECKING
        nextRead()
      }
      else -> {
        if (!written) throw ReadStopped(accepted = true)
        nextRead()
        writtenInCall = 0
      }
    }
  }

  fun emitting(
    count: Int,
    position: Int,
  ) {
    if (count < imageSize) return
    if (phase == LAST || writtenInCall == LIBPNG_CHECK_BUFFER) {
      phase = CHECKING
      if (position == readEnds[read]) nextRead()
      writtenInCall = 0
    }
    writtenInCall++
    written = true
  }

  fun emitted(count: Int) {
    if (count == imageSize) phase = LAST
  }

  private fun nextRead() {
    read++
    if (read >= readEnds.size) throw ReadStopped(accepted = false)
  }
}

private class ReadStopped(
  val accepted: Boolean,
) : Exception()

internal class ZlibStream(
  val bytes: ByteArray,
  val end: Int,
  private val reads: LibpngReads? = null,
) {
  fun u8(at: Int): Int {
    reads?.pull(at)
    if (at < 0 || at >= end) broken()
    return bytes[at].toInt() and 0xFF
  }

  fun u16le(at: Int): Int = u8(at) or (u8(at + 1) shl 8)

  fun u32(at: Int): Long =
    (((u8(at) shl 8) or u8(at + 1)).toLong() shl 16) or ((u8(at + 2) shl 8) or u8(at + 3)).toLong()
}

private class BrokenStream : Exception()

internal fun broken(): Nothing = throw BrokenStream()

internal const val LIBPNG_IDAT_READ_SIZE = 8192

private const val LIBPNG_CHECK_BUFFER = 1024
private const val ROWS = 0
private const val LAST = 1
private const val CHECKING = 2
private const val INITIAL_CAPACITY = 1024
