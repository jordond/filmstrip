package dev.jordond.filmstrip.ffmpeg.still

import dev.jordond.filmstrip.ffmpeg.FfmpegConfig
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.internal.still.FfmpegStillEncoder
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.still.WebpBytes
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.math.abs
import kotlin.test.Test

class FfmpegStillEncoderMediaTest {
  private val runtime = FfmpegRuntime.of(FfmpegConfig(executablePath = hostFfmpeg))
  private val encoder = FfmpegStillEncoder(runtime, SystemTemporaryDirectory)

  @Test
  fun `a picture with a clear band writes a webp with that band clear`() =
    runBlocking<Unit> {
      if (!hasLibwebp()) return@runBlocking

      val written = encoder.webp(bandPicture(), BAND_SIZE, QUALITY).shouldBeInstanceOf<WebpBytes.Written>()
      val decoded = decodedWebp(hostFfmpeg, written.bytes, BAND_SIZE)

      for (x in listOf(4, BAND_SIZE.width / 2, BAND_SIZE.width - 5)) {
        decoded.channel(BAND_SIZE, x, 4, ALPHA) shouldBe OPAQUE
        decoded.channel(BAND_SIZE, x, BAND_SIZE.height - 5, ALPHA) shouldBe 0
        withClue("colour at $x") {
          abs(decoded.channel(BAND_SIZE, x, 4, 0) - BAND_COLOUR_RED) shouldBeLessThan TOLERANCE
          abs(decoded.channel(BAND_SIZE, x, 4, 1) - BAND_COLOUR_GREEN) shouldBeLessThan TOLERANCE
          abs(decoded.channel(BAND_SIZE, x, 4, 2) - BAND_COLOUR_BLUE) shouldBeLessThan TOLERANCE
        }
      }
    }

  @Test
  fun `a lower quality writes fewer bytes on a busy picture`() =
    runBlocking<Unit> {
      if (!hasLibwebp()) return@runBlocking

      val low = encoder.webp(noisePicture(), NOISE_SIZE, LOW_QUALITY).shouldBeInstanceOf<WebpBytes.Written>()
      val high = encoder.webp(noisePicture(), NOISE_SIZE, QUALITY).shouldBeInstanceOf<WebpBytes.Written>()

      high.bytes.size shouldBeGreaterThan low.bytes.size
    }

  private suspend fun hasLibwebp(): Boolean =
    (runtime.toolchain() as? ToolchainResult.Available)?.toolchain?.hasEncoder("libwebp") == true

  private companion object {
    const val QUALITY = 90
    const val LOW_QUALITY = 20
    const val ALPHA = 3
    const val TOLERANCE = 16
  }
}
