package dev.jordond.filmstrip.picture.png

internal class Huffman(
  lengths: IntArray,
  tableBits: Int,
) {
  val counts = IntArray(MAX_CODE_LENGTH + 1)
  val symbols = IntArray(lengths.size)

  val table: IntArray?

  val tableMask: Int

  init {
    for (length in lengths) counts[length]++
    val offsets = IntArray(MAX_CODE_LENGTH + 1)
    for (length in 1 until MAX_CODE_LENGTH) offsets[length + 1] = offsets[length] + counts[length]
    for ((symbol, length) in lengths.withIndex()) {
      if (length != 0) symbols[offsets[length]++] = symbol
    }
    val longest = (MAX_CODE_LENGTH downTo 1).firstOrNull { counts[it] != 0 } ?: 0
    tableMask = (1 shl minOf(longest, tableBits)) - 1
    table = lookupTable(tableBits)
  }

  fun longCode(
    buffer: Int,
    count: Int,
  ): Int {
    if (count < MAX_CODE_LENGTH) return 0
    var code = 0
    var first = 0
    var index = 0
    for (length in 1..MAX_CODE_LENGTH) {
      code = code or ((buffer ushr (length - 1)) and 1)
      val codes = counts[length]
      if (code - first < codes) return (symbols[index + code - first] shl 4) or length
      index += codes
      first = (first + codes) shl 1
      code = code shl 1
    }
    return 0
  }

  private fun lookupTable(tableBits: Int): IntArray? {
    val table = IntArray(tableMask + 1)
    var code = 0
    var index = 0
    for (length in 1..MAX_CODE_LENGTH) {
      repeat(counts[length]) {
        if (length <= tableBits) {
          val reversed = ((REVERSED[code and 0xFF] shl 8) or REVERSED[code ushr 8]) ushr (16 - length)
          val entry = (symbols[index] shl 4) or length
          var at = reversed
          while (at < table.size) {
            table[at] = entry
            at += 1 shl length
          }
        }
        index++
        code++
      }
      if (code > (1 shl length)) return null
      code = code shl 1
    }
    return table
  }
}

internal const val MAX_CODE_LENGTH = 15

private val REVERSED =
  IntArray(256) { byte -> (0 until 8).fold(0) { reversed, bit -> reversed or (((byte ushr bit) and 1) shl (7 - bit)) } }
