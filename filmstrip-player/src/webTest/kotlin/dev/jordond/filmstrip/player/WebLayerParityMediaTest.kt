package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.player.contract.ClipParityBackend
import dev.jordond.filmstrip.player.contract.LayerParityContractTest
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration

class WebLayerParityMediaTest : LayerParityContractTest(WebLayerParity) {
  @Test
  fun aThumbnailInsideALayerAndOneBeforeItEqualTheExport() =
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
            val frame = thumbnail.frame()
            assertFramesSimilar(
              exportFrame(edit, thumbnail.presentationTime),
              frame,
              minPsnrDb,
              minSsim,
              "the thumbnail at $at",
            )
            frame
          } finally {
            thumbnail.image.close()
          }
        }
      assertFramesDiffer(frames.first(), frames.last(), message = "the thumbnail drew no layer")
    }

  private companion object {
    const val REVISION = 11L
  }
}

private object WebLayerParity : ClipParityBackend by WebClipParity {
  override val minPsnrDb: Double get() = CHROMA_SUBSAMPLED_LAYER_MIN_PSNR_DB
}

private const val CHROMA_SUBSAMPLED_LAYER_MIN_PSNR_DB = 28.0
