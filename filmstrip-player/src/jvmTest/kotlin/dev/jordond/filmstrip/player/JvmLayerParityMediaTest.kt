package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.player.contract.LayerParityContractTest
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration

class JvmLayerParityMediaTest : LayerParityContractTest(JvmClipParity) {
  @Test
  fun `a thumbnail inside a layer and one before it equal the export`() =
    contractTest {
      val edit = layered(HALF)
      val source =
        platformPlayback(FilmstripBuilder()).createThumbnailSource(
          ThumbnailRequest(edit, Duration.ZERO, FIXTURE_FRAME.height, REVISION, precise = true),
          CONTRACT_COMPONENTS,
        ) ?: fail("no thumbnail source claimed the layered edit")

      val frames =
        listOf(BEFORE_LAYER, INSIDE_LAYER).map { at ->
          val thumbnail = source.awaitThumbnail(ThumbnailRequest(edit, at, FIXTURE_FRAME.height, REVISION, true))
          try {
            val frame =
              TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))
            assertFramesSimilar(
              jvmExportFrame(edit, thumbnail.presentationTime),
              frame,
              ENCODED_MIN_PSNR_DB,
              ENCODED_MIN_SSIM,
              "the thumbnail at $at",
            )
            frame
          } finally {
            thumbnail.image.close()
          }
        }
      assertFramesDiffer(frames.first(), frames.last(), message = "the thumbnail drew no layer")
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

  private companion object {
    const val REVISION = 11L
  }
}
