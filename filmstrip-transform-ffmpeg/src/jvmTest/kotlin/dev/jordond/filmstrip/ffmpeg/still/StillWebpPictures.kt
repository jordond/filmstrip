package dev.jordond.filmstrip.ffmpeg.still

import dev.jordond.filmstrip.geometry.Size
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.io.File

internal val BAND_SIZE = Size(64, 32)
internal val NOISE_SIZE = Size(128, 128)
internal const val BAND_COLOUR_RED = 200
internal const val BAND_COLOUR_GREEN = 80
internal const val BAND_COLOUR_BLUE = 40

internal fun bandPicture(): ByteArray =
  ByteArray(BAND_SIZE.width * BAND_SIZE.height * RGBA) { index ->
    val row = index / RGBA / BAND_SIZE.width
    val opaque = row < BAND_SIZE.height / 2
    when (index % RGBA) {
      0 -> if (opaque) BAND_COLOUR_RED else 0
      1 -> if (opaque) BAND_COLOUR_GREEN else 0
      2 -> if (opaque) BAND_COLOUR_BLUE else 0
      else -> if (opaque) OPAQUE else 0
    }.toByte()
  }

internal fun noisePicture(): ByteArray =
  ByteArray(NOISE_SIZE.width * NOISE_SIZE.height * RGBA) { index ->
    val pixel = index / RGBA
    val x = pixel % NOISE_SIZE.width
    val y = pixel / NOISE_SIZE.width
    when (index % RGBA) {
      0 -> (x * 7 + y * 13) % BYTE_VALUES
      1 -> (x * y) % BYTE_VALUES
      2 -> (x * x + y * 3) % BYTE_VALUES
      else -> OPAQUE
    }.toByte()
  }

internal fun decodedWebp(
  ffmpeg: String,
  webp: ByteArray,
  size: Size,
): ByteArray {
  val file = File.createTempFile("filmstrip-still", ".webp").apply { deleteOnExit() }
  file.writeBytes(webp)
  val process =
    ProcessBuilder(ffmpeg, "-v", "error", "-i", file.path, "-f", "rawvideo", "-pix_fmt", "rgba", "-")
      .redirectError(ProcessBuilder.Redirect.INHERIT)
      .start()
  val rgba = process.inputStream.readAllBytes()
  withClue("ffmpeg could not decode the WebP") { process.waitFor() shouldBe 0 }
  rgba.size shouldBe size.width * size.height * RGBA
  return rgba
}

internal fun ByteArray.channel(
  size: Size,
  x: Int,
  y: Int,
  channel: Int,
): Int = this[(y * size.width + x) * RGBA + channel].toInt() and OPAQUE

internal const val RGBA = 4
internal const val OPAQUE = 255
private const val BYTE_VALUES = 256
