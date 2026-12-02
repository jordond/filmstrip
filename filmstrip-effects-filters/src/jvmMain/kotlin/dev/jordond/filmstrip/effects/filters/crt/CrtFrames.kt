package dev.jordond.filmstrip.effects.filters.crt

import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.geometry.Size
import java.util.stream.IntStream
import kotlin.math.floor
import kotlin.math.roundToInt

internal class CrtFrames private constructor(
  val leftColumn: Sidecar,
  val rightColumn: Sidecar,
  val topRow: Sidecar,
  val bottomRow: Sidecar,
  val across: Sidecar,
  val down: Sidecar,
  val multiplier: Sidecar,
  val coverage: Sidecar,
) {
  val sidecars: List<Sidecar>
    get() = listOf(leftColumn, rightColumn, topRow, bottomRow, across, down, multiplier, coverage)

  companion object {
    fun of(
      params: CrtParams,
      frame: Size,
    ): CrtFrames {
      val width = frame.width
      val height = frame.height
      val gray = List(GRAY_FRAMES) { SixteenBitImage(width, height, channels = 1) }
      val (left, right, top, bottom) = gray
      val across = gray[ACROSS]
      val down = gray[DOWN]
      val coverage = gray[COVERAGE]
      val multiplier = SixteenBitImage(width, height, channels = RGB)

      IntStream.range(0, height).parallel().forEach { y ->
        val v = (y + CENTRE) / height
        for (x in 0 until width) {
          val u = (x + CENTRE) / width
          val source = CrtSignal.barrelMap(u, v, width, height, params.barrelK)
          val column = source[0] * width - CENTRE
          val row = source[1] * height - CENTRE
          val firstColumn = floor(column)
          val firstRow = floor(row)
          left.put(x, y, 0, firstColumn.toInt().coerceIn(0, width - 1))
          right.put(x, y, 0, (firstColumn.toInt() + 1).coerceIn(0, width - 1))
          top.put(x, y, 0, firstRow.toInt().coerceIn(0, height - 1))
          bottom.put(x, y, 0, (firstRow.toInt() + 1).coerceIn(0, height - 1))
          across.putShare(x, y, 0, column - firstColumn)
          down.putShare(x, y, 0, row - firstRow)
          coverage.putShare(x, y, 0, CrtSignal.coverageAt(u, v, width, height, params.barrelK))
          for (channel in 0 until RGB) {
            multiplier.putShare(
              x,
              y,
              channel,
              CrtSignal.multiplierAt(u, v, width, height, params, channel) / params.gain,
            )
          }
        }
      }

      return CrtFrames(
        leftColumn = left.sidecar(),
        rightColumn = right.sidecar(),
        topRow = top.sidecar(),
        bottomRow = bottom.sidecar(),
        across = across.sidecar(),
        down = down.sidecar(),
        multiplier = multiplier.sidecar(),
        coverage = coverage.sidecar(),
      )
    }
  }
}

private class SixteenBitImage(
  private val width: Int,
  height: Int,
  private val channels: Int,
) {
  private val magic = if (channels == 1) "P5" else "P6"
  private val header = "$magic\n$width $height\n$FULL_CODE\n".encodeToByteArray()
  private val bytes = header.copyOf(header.size + width * height * channels * BYTES_PER_SAMPLE)

  fun put(
    x: Int,
    y: Int,
    channel: Int,
    code: Int,
  ) {
    val at = header.size + ((y * width + x) * channels + channel) * BYTES_PER_SAMPLE
    bytes[at] = (code shr BITS_PER_BYTE).toByte()
    bytes[at + 1] = code.toByte()
  }

  fun putShare(
    x: Int,
    y: Int,
    channel: Int,
    share: Double,
  ) = put(x, y, channel, (share * FULL_CODE).roundToInt().coerceIn(0, FULL_CODE))

  fun sidecar(): Sidecar = Sidecar(bytes, if (channels == 1) GRAY_EXTENSION else RGB_EXTENSION)
}

internal const val GRAY_EXTENSION = "pgm"

internal const val RGB_EXTENSION = "ppm"

internal const val FULL_CODE = 65535

private const val GRAY_FRAMES = 7
private const val ACROSS = 4
private const val DOWN = 5
private const val COVERAGE = 6
private const val RGB = 3
private const val CENTRE = 0.5
private const val BYTES_PER_SAMPLE = 2
private const val BITS_PER_BYTE = 8
