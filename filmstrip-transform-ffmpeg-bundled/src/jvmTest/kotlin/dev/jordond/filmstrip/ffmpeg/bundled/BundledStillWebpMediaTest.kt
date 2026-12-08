package dev.jordond.filmstrip.ffmpeg.bundled

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.ffmpeg.FfmpegBinariesResult
import dev.jordond.filmstrip.ffmpeg.registeredFfmpegEngine
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.still.WebpBytes
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

class BundledStillWebpMediaTest {
  private val filmstrip = Filmstrip { ffmpegBundledBackend() }

  @Test
  fun `the carried ffmpeg writes a webp with its clear band clear`() =
    runTest(timeout = TIMEOUT) {
      val encoder =
        filmstrip
          .components()
          .registeredFfmpegEngine()
          .shouldNotBeNull()
          .stillEncoder()
      val ffmpeg =
        BundledBinaries.Default
          .locate()
          .shouldBeInstanceOf<FfmpegBinariesResult.Found>()
          .ffmpeg

      val written = encoder.webp(picture(), SIZE, QUALITY).shouldBeInstanceOf<WebpBytes.Written>()
      val decoded = decode(ffmpeg, written.bytes)

      for (x in listOf(4, SIZE.width / 2, SIZE.width - 5)) {
        channel(decoded, x, 4, ALPHA) shouldBe OPAQUE
        channel(decoded, x, SIZE.height - 5, ALPHA) shouldBe 0
        withClue("colour at $x") {
          (abs(channel(decoded, x, 4, 0) - RED) < TOLERANCE) shouldBe true
          (abs(channel(decoded, x, 4, 1) - GREEN) < TOLERANCE) shouldBe true
          (abs(channel(decoded, x, 4, 2) - BLUE) < TOLERANCE) shouldBe true
        }
      }
    }

  private fun picture(): ByteArray =
    ByteArray(SIZE.width * SIZE.height * RGBA) { index ->
      val opaque = index / RGBA / SIZE.width < SIZE.height / 2
      when (index % RGBA) {
        0 -> if (opaque) RED else 0
        1 -> if (opaque) GREEN else 0
        2 -> if (opaque) BLUE else 0
        else -> if (opaque) OPAQUE else 0
      }.toByte()
    }

  private fun decode(
    ffmpeg: String,
    webp: ByteArray,
  ): ByteArray {
    val file = File.createTempFile("filmstrip-bundled-still", ".webp").apply { deleteOnExit() }
    file.writeBytes(webp)
    val process =
      ProcessBuilder(ffmpeg, "-v", "error", "-i", file.path, "-f", "rawvideo", "-pix_fmt", "rgba", "-")
        .redirectError(ProcessBuilder.Redirect.INHERIT)
        .start()
    val rgba = process.inputStream.readAllBytes()
    process.waitFor() shouldBe 0
    rgba.size shouldBe SIZE.width * SIZE.height * RGBA
    return rgba
  }

  private fun channel(
    rgba: ByteArray,
    x: Int,
    y: Int,
    channel: Int,
  ): Int = rgba[(y * SIZE.width + x) * RGBA + channel].toInt() and OPAQUE

  private companion object {
    val SIZE = Size(64, 32)
    val TIMEOUT = 3.minutes
    const val QUALITY = 90
    const val RGBA = 4
    const val ALPHA = 3
    const val OPAQUE = 255
    const val RED = 200
    const val GREEN = 80
    const val BLUE = 40
    const val TOLERANCE = 16
  }
}
