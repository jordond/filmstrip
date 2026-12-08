package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.ffmpeg.ffmpegBackend
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.player.internal.thumbnail.FfmpegThumbnailPlanner
import dev.jordond.filmstrip.still.StillBytes
import dev.jordond.filmstrip.still.StillFormat
import dev.jordond.filmstrip.still.StillResult
import dev.jordond.filmstrip.still.StillSpec
import dev.jordond.filmstrip.still.encodeStill
import dev.jordond.filmstrip.still.frame
import dev.jordond.filmstrip.still.still
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class FfmpegStillWebpMediaTest {
  private val filmstrip = Filmstrip { ffmpegBackend() }

  @Test
  fun `a still written as webp decodes at the height asked for`() =
    runBlocking<Unit> {
      if (!hasLibwebp()) return@runBlocking

      val result =
        filmstrip.still(
          jvmFixtureComposition(),
          AT,
          MediaSink.Temporary,
          StillSpec(format = StillFormat.Webp, heightPx = HEIGHT),
        )

      val success = result.shouldBeInstanceOf<StillResult.Success>()
      val file = File(success.output.shouldBeInstanceOf<MediaOutput.File>().path)
      try {
        file.extension shouldBe "webp"
        success.size.height shouldBe HEIGHT
        decodedBytes(file) shouldBe success.size.width * HEIGHT * RGBA
      } finally {
        file.delete()
      }
    }

  @Test
  fun `a frame the backend rendered encodes as webp`() =
    runBlocking<Unit> {
      if (!hasLibwebp()) return@runBlocking

      val frame = filmstrip.frame(jvmFixtureComposition(), AT, HEIGHT).shouldBeInstanceOf<FrameResult.Success>()
      val encoded = frame.image.use { it.encodeStill(StillSpec(format = StillFormat.Webp)) }

      val bytes = encoded.shouldBeInstanceOf<StillBytes.Success>().bytes
      bytes.copyOfRange(0, RIFF.length).decodeToString() shouldBe RIFF
      bytes.copyOfRange(WEBP_AT, WEBP_AT + WEBP.length).decodeToString() shouldBe WEBP
    }

  @Test
  fun `a frame from a planner with no engine refuses webp naming libwebp`() =
    runBlocking<Unit> {
      val planner = FfmpegThumbnailPlanner(ComponentRegistry.Builder().build())
      planner.stillEncoder.shouldBeNull()

      val frame = PlatformImage(BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB), planner.stillEncoder)
      val encoded = frame.use { it.encodeStill(StillSpec(format = StillFormat.Webp)) }

      val error = encoded.shouldBeInstanceOf<StillBytes.Failure>().error
      error.shouldBeInstanceOf<FilmstripError.UnsupportedStillFormat>().message shouldContain "libwebp"
    }

  private fun hasLibwebp(): Boolean {
    val process = ProcessBuilder(hostFfmpeg, "-hide_banner", "-encoders").redirectErrorStream(true).start()
    val listing = process.inputStream.readAllBytes().decodeToString()
    process.waitFor()
    return listing.lines().any { it.contains(" libwebp ") }
  }

  private fun decodedBytes(file: File): Int {
    val process =
      ProcessBuilder(hostFfmpeg, "-v", "error", "-i", file.path, "-f", "rawvideo", "-pix_fmt", "rgba", "-")
        .redirectError(ProcessBuilder.Redirect.INHERIT)
        .start()
    val size = process.inputStream.readAllBytes().size
    withClue("ffmpeg could not decode the WebP") { process.waitFor() shouldBe 0 }
    return size
  }

  private companion object {
    val AT = 500.milliseconds
    const val HEIGHT = 360
    const val WIDTH = 16
    const val RGBA = 4
    const val RIFF = "RIFF"
    const val WEBP = "WEBP"
    const val WEBP_AT = 8
  }
}
