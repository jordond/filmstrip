package dev.jordond.filmstrip.ffmpeg.support

internal class Yuv420Frame(
  val width: Int,
  val height: Int,
  private val bytes: ByteArray,
) {
  fun luma(
    x: Int,
    y: Int,
  ): Int = bytes[y * width + x].toInt() and BYTE

  fun cb(
    column: Int,
    row: Int,
  ): Int = bytes[width * height + row * (width / 2) + column].toInt() and BYTE

  fun cr(
    column: Int,
    row: Int,
  ): Int = bytes[width * height + (width / 2) * (height / 2) + row * (width / 2) + column].toInt() and BYTE
}
