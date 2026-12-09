package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.internal.thumbnail.AvThumbnailSource
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import dev.jordond.filmstrip.transform.internal.seekTolerance
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.concurrent.AtomicReference
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration

class AppleThumbnailContractHardwareTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a thumbnail matches the export at the frame it rendered`() =
    contractTest {
      val composition = appleFixtureComposition()
      val request =
        ThumbnailRequest(composition, PROBE_POSITIONS.first(), FIXTURE_FRAME.height, REVISION, precise = true)

      val thumbnail = source(request).awaitThumbnail(request)
      try {
        thumbnail.frame().size shouldBe FIXTURE_FRAME

        val exported = appleFixtureExportFrame(composition, thumbnail.presentationTime)
        assertFramesSimilar(
          expected = exported,
          actual = thumbnail.frame(),
          message = "the thumbnail and the export disagree at ${thumbnail.presentationTime}",
        )
      } finally {
        thumbnail.image.close()
      }
    }

  @Test
  fun `a thumbnail under a caption breaks its lines where the export does`() =
    contractTest {
      val composition = appleFixtureComposition(listOf(TextOverlay(CAPTION, CAPTION_STYLE)))
      val request = ThumbnailRequest(composition, PROBE_POSITIONS.first(), CAP_HEIGHT, REVISION, precise = true)

      val thumbnail = source(request).awaitThumbnail(request)
      try {
        val frame = thumbnail.frame()
        frame.size.height shouldBe CAP_HEIGHT

        val exported = appleFixtureExportFrame(composition, thumbnail.presentationTime)
        exported.size shouldBe FIXTURE_FRAME

        assertFramesSimilar(
          expected = exported.scaledTo(frame.size),
          actual = frame,
          minPsnrDb = CAPTION_MIN_PSNR_DB,
          minSsim = CAPTION_MIN_SSIM,
          message = "the thumbnail wrapped the caption differently to the export",
        )
      } finally {
        thumbnail.image.close()
      }
    }

  @Test
  fun `a thumbnail lands on the frame asked for however precise the request was`() =
    contractTest {
      val composition = appleFixtureComposition()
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
  fun `a thumbnail inside a photo's span matches the export`() =
    contractTest {
      val composition = applePhotoComposition()
      val inside = CLIP_LENGTH + PHOTO_LENGTH * PHOTO_FRACTION
      val request = ThumbnailRequest(composition, inside, FIXTURE_FRAME.height, REVISION, precise = true)

      val thumbnail = source(request).awaitThumbnail(request)
      try {
        val frame = thumbnail.frame()
        frame.size shouldBe FIXTURE_FRAME

        frame.centre() shouldBeCloseTo PHOTO_COLOR

        assertFramesSimilar(
          expected = appleExportFrame(composition, thumbnail.presentationTime),
          actual = frame,
          message = "the strip and the export disagree inside the photo at ${thumbnail.presentationTime}",
        )
      } finally {
        thumbnail.image.close()
      }
    }

  @Test
  fun `a cancelled request never delivers`() =
    contractTest {
      val composition = appleFixtureComposition()
      val request = ThumbnailRequest(composition, PROBE_POSITIONS.first(), CAP_HEIGHT, REVISION, precise = true)
      val delivered = AtomicReference<FrameResult?>(null)

      val cancelled = source(request) as AvThumbnailSource
      cancelled.requestThumbnail(request) { delivered.value = it }.cancel()
      awaitStep("the cancelled request's work to settle") { cancelled.awaitRequestsSettled() }

      delivered.value shouldBe null

      val served = source(request).awaitThumbnail(request)
      served.image.close()
    }

  private fun source(request: ThumbnailRequest): ThumbnailSource =
    platformPlayback(FilmstripBuilder()).createThumbnailSource(request, CONTRACT_COMPONENTS)
      ?: fail("no thumbnail source claimed the fixture")

  private companion object {
    const val REVISION = 1L

    const val CAPTION_MIN_PSNR_DB = 25.0
    const val CAPTION_MIN_SSIM = 0.96
  }
}

private suspend fun ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): FrameResult.Success =
  awaitStep("a thumbnail at ${request.position}") {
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
  }

private fun FrameResult.Success.driftFrom(asked: Duration): Duration = (presentationTime - asked).absoluteValue

private fun FrameResult.Success.frame(): TestFrame = image.toTestFrame()

private fun PlatformImage.toTestFrame(): TestFrame = TestFrame(toRgba8888(), Size(widthPx, heightPx))
