package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.player.PlaybackError
import kotlin.time.Duration

internal fun interface HdrPreviewReadback {
  suspend fun hdrFrameAt(position: Duration): HdrPreviewResult
}

internal sealed interface HdrPreviewResult {
  class Success(
    val frame: HdrPreviewFrame,
  ) : HdrPreviewResult

  class Failure(
    val error: PlaybackError,
  ) : HdrPreviewResult
}

internal class HdrPreviewFrame(
  val codes: ShortArray,
  val size: Size,
  val presentationTime: Duration,
  val transfer: HdrTransfer,
) {
  init {
    require(codes.size == size.width * size.height * CHANNELS) {
      "A ${size.width}x${size.height} frame holds ${size.width * size.height * CHANNELS} codes, not ${codes.size}."
    }
  }

  fun codesAt(
    x: Int,
    y: Int,
  ): IntArray {
    val at = (y * size.width + x) * CHANNELS
    return IntArray(CHANNELS) { codes[at + it].toInt() }
  }

  companion object {
    fun fromSignal(
      signal: FloatArray,
      size: Size,
      presentationTime: Duration,
      transfer: HdrTransfer,
    ): HdrPreviewFrame {
      val pixel = FloatArray(CHANNELS)
      val codes = ShortArray(signal.size)
      for (at in signal.indices step CHANNELS) {
        signal.copyInto(pixel, 0, at, at + CHANNELS)
        tenBitCodesFromSignal(pixel).forEachIndexed { channel, code -> codes[at + channel] = code.toShort() }
      }
      return HdrPreviewFrame(codes, size, presentationTime, transfer)
    }

    private const val CHANNELS = 3
  }
}
