package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.color.SMPTE_C_PRIMARIES
import dev.jordond.filmstrip.color.sdSourceDisplayed
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import dev.jordond.filmstrip.transform.internal.seekTolerance
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class JvmThumbnailContractMediaTest {
  @Test
  fun `a thumbnail matches the export at the frame it rendered`() =
    contractTest {
      val composition = jvmFixtureComposition(listOf(Brightness(DIM)))
      val request =
        ThumbnailRequest(composition, PROBE_POSITIONS.first(), FIXTURE_FRAME.height, REVISION, precise = true)

      val thumbnail = source(request).awaitThumbnail(request)
      try {
        thumbnail.frame().size shouldBe FIXTURE_FRAME

        val exported = jvmExportFrame(composition, thumbnail.presentationTime)
        assertFramesSimilar(
          expected = exported,
          actual = thumbnail.frame(),
          minPsnrDb = ENCODED_MIN_PSNR_DB,
          minSsim = ENCODED_MIN_SSIM,
          message = "the thumbnail and the export disagree at ${thumbnail.presentationTime}",
        )
      } finally {
        thumbnail.image.close()
      }
    }

  @Test
  fun `a thumbnail lands on the frame asked for however precise the request was`() =
    contractTest {
      val composition = jvmFixtureComposition()
      val exact = seekTolerance(precise = true, FIXTURE_FRAME_STEP, FIXTURE_SYNC_INTERVAL)

      for (precise in listOf(true, false)) {
        val request = ThumbnailRequest(composition, MID_GOP_POSITION, FIXTURE_FRAME.height, REVISION, precise)
        val thumbnail = source(request).awaitThumbnail(request)
        try {
          withClue("precise=$precise landed at ${thumbnail.presentationTime}") {
            thumbnail.driftFrom(MID_GOP_POSITION) shouldBeLessThanOrEqualTo exact
          }
        } finally {
          thumbnail.image.close()
        }
      }
    }

  @Test
  fun `a thumbnail read forward reports the slot it rounds to`() =
    contractTest {
      val composition = jvmTwoClipComposition()

      for (position in listOf(LATE_ROUNDS_DOWN, LATE_ROUNDS_UP)) {
        val request = ThumbnailRequest(composition, position, FIXTURE_FRAME.height, REVISION, precise = true)
        val thumbnail = source(request).awaitThumbnail(request)
        try {
          thumbnail.presentationTime shouldBe outputSlotTime(outputSlotOf(position, FIXTURE_RATE), FIXTURE_RATE)
        } finally {
          thumbnail.image.close()
        }
      }
    }

  @Test
  fun `a thumbnail of an SD clip shows what its kept file displays`() =
    contractTest {
      val clip = File.createTempFile("filmstrip-sd-thumbnail", ".mp4")
      val filter =
        "color=c=$SD_BAR:s=${SD_SIDE}x$SD_SIDE:r=30:d=0.4,scale=out_color_matrix=bt601,format=yuv420p," +
          "setparams=colorspace=smpte170m:color_primaries=smpte170m:color_trc=smpte170m"
      runFfmpeg("-f", "lavfi", "-i", filter, "-c:v", "libx264", "-crf", "10", clip.path)
      try {
        val stored = runFfmpeg("-i", clip.path, "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-")
        val shown =
          sdSourceDisplayed(
            DoubleArray(RGB) { (stored[it].toInt() and BYTE_MASK) / MAX_CODE },
            SMPTE_C_PRIMARIES,
          )
        val composition = compositionOf { clip(MediaSource.ofPath(clip.path)) }
        val request = ThumbnailRequest(composition, Duration.ZERO, SD_SIDE, REVISION, precise = true)
        val thumbnail = source(request).awaitThumbnail(request)
        try {
          val pixels = thumbnail.frame().pixels
          DoubleArray(RGB) { (pixels[it].toInt() and BYTE_MASK) / MAX_CODE }.forEachIndexed { channel, read ->
            withClue("channel $channel read ${read * MAX_CODE} against ${shown[channel] * MAX_CODE}") {
              abs(read - shown[channel]) * MAX_CODE shouldBeLessThanOrEqualTo SD_CODES
            }
          }
        } finally {
          thumbnail.image.close()
        }
      } finally {
        clip.delete()
      }
    }

  private fun runFfmpeg(vararg arguments: String): ByteArray {
    val process =
      ProcessBuilder(listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error") + arguments)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    val output = process.inputStream.readBytes()
    process.waitFor() shouldBe 0
    return output
  }

  @Test
  fun `a served thumbnail leaves no pump running`() =
    contractTest {
      val baseline = runningPumps()
      val composition = jvmFixtureComposition(listOf(Brightness(DIM)))
      val request =
        ThumbnailRequest(composition, PROBE_POSITIONS.last(), FIXTURE_FRAME.height, REVISION, precise = true)

      source(request).awaitThumbnail(request).image.close()

      awaitContract("the served pump to exit") { (runningPumps() - baseline).isEmpty() }
    }

  @Test
  fun `a cancelled request kills the pump it spawned`() =
    contractTest {
      val baseline = runningFramePumps()
      val composition = jvmFixtureComposition(listOf(Brightness(DIM)))
      val request =
        ThumbnailRequest(composition, PROBE_POSITIONS.last(), FIXTURE_FRAME.height, REVISION, precise = true)
      val delivered = AtomicReference<FrameResult?>(null)

      val handle = source(request).requestThumbnail(request) { delivered.set(it) }
      awaitContract("the thumbnail pump to spawn") { (runningFramePumps() - baseline).isNotEmpty() }
      handle.cancel()

      awaitContract("the cancelled pump to go") { (runningFramePumps() - baseline).none { it.isAlive } }

      delivered.get() shouldBe null
    }

  private fun source(request: ThumbnailRequest): ThumbnailSource =
    platformPlayback(FilmstripBuilder()).createThumbnailSource(request, CONTRACT_COMPONENTS)
      ?: fail("no thumbnail source claimed the fixture")

  private companion object {
    const val REVISION = 1L

    const val DIM = 0.4f

    val LATE_ROUNDS_DOWN = 1_010.milliseconds
    val LATE_ROUNDS_UP = 1_025.milliseconds
  }
}

private suspend fun ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): FrameResult.Success =
  suspendCancellableCoroutine { continuation ->
    val handle: Cancellable =
      requestThumbnail(request) { result ->
        if (!continuation.isActive) return@requestThumbnail
        when (result) {
          is FrameResult.Success -> continuation.resume(result)
          is FrameResult.Failure -> continuation.resume(fail("the thumbnail failed: ${result.error.message}"))
        }
      }
    continuation.invokeOnCancellation { handle.cancel() }
  }

private const val RGB = 3
private const val BYTE_MASK = 0xFF
private const val MAX_CODE = 255.0
private const val SD_SIDE = 64

private const val SD_BAR = "0x33CC80"

private const val SD_CODES = 4.0

private fun FrameResult.Success.driftFrom(asked: Duration): Duration = (presentationTime - asked).absoluteValue

private fun FrameResult.Success.frame(): TestFrame = image.toTestFrame()

private fun PlatformImage.toTestFrame(): TestFrame = TestFrame(toRgba8888(), Size(widthPx, heightPx))
