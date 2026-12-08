package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.player.contract.PixelFixture
import dev.jordond.filmstrip.player.contract.PlayerPixelContractTest
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlin.test.Test
import kotlin.time.Duration

class AndroidPixelContractMediaTest : PlayerPixelContractTest() {
  override fun createEngine(scope: CoroutineScope): PlayerEngine =
    Media3PlayerEngine(
      parent = scope,
      context = contractContext(),
      planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
      config = PlayerConfig(),
      keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
    )

  override val fixture: PixelFixture =
    PixelFixture(
      composition = androidFixtureComposition(listOf(Brightness(DIM))),
      parameterChanged = androidFixtureComposition(listOf(Brightness(BRIGHT))),
      positions = PROBE_POSITIONS,
    )

  override suspend fun exportFrame(
    composition: Composition,
    position: Duration,
  ): TestFrame = androidExportFrame(composition, position)

  override val minSsim: Double get() = ENCODED_MIN_SSIM

  @Test
  fun aPreviewInsideAPhotosSpanMatchesTheExport() =
    contractTest { scope ->
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        val composition = androidPhotoComposition(listOf(Brightness(DIM)))
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val preview = engine.readback.awaitFrame(PHOTO_PROBE)
        val frame = preview.asTestFrame()

        frame.centre() shouldBeNothingLike BLACK
        frame.centre() shouldBeNothingLike PHOTO_COLOR

        assertFramesSimilar(
          expected = androidExportFrame(composition, preview.presentationTime),
          actual = frame,
          minSsim = ENCODED_MIN_SSIM,
          message = "the preview and the export disagree inside the photo at ${preview.presentationTime}",
        )
      }
    }

  @Test
  fun aPanOverAPhotoPreviewsTheWayItExports() =
    contractTest { scope ->
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        val composition = androidPannedPhotoComposition()
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val exported = mutableListOf<TestFrame>()
        val drawn =
          PAN_FRACTIONS.map { fraction ->
            val preview = engine.readback.awaitFrame(PHOTO_START + PHOTO_LENGTH * fraction)
            val frame = preview.asTestFrame()
            val export = androidExportFrame(composition, preview.presentationTime)
            exported += export

            assertFramesSimilar(
              expected = export,
              actual = frame,
              minPsnrDb = PAN_MIN_PSNR_DB,
              minSsim = ENCODED_MIN_SSIM,
              message = "the preview and the export disagree $fraction through the pan",
            )
            frame
          }

        assertFramesDiffer(
          expected = drawn.first(),
          actual = drawn.last(),
          message = "the pan drew the same frame at ${PAN_FRACTIONS.first()} and ${PAN_FRACTIONS.last()}",
        )
        assertFramesDiffer(
          expected = exported.last(),
          actual = drawn.first(),
          minPsnrDb = PAN_MIN_PSNR_DB,
          minSsim = ENCODED_MIN_SSIM,
          message = "the reading at ${PAN_FRACTIONS.first()} matched the export at ${PAN_FRACTIONS.last()}",
        )
      }
    }

  @Test
  fun aPanOverAVideoClipPreviewsTheWayItExports() =
    contractTest { scope ->
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        val composition = androidPannedClipComposition()
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val exported = mutableListOf<TestFrame>()
        val drawn =
          PAN_FRACTIONS.map { fraction ->
            val preview = engine.readback.awaitFrame(PANNED_CLIP_START + CLIP_LENGTH * fraction)
            val frame = preview.asTestFrame()
            val export = androidExportFrame(composition, preview.presentationTime)
            exported += export

            assertFramesSimilar(
              expected = export,
              actual = frame,
              minPsnrDb = CLIP_PAN_MIN_PSNR_DB,
              minSsim = CLIP_PAN_MIN_SSIM,
              message = "the preview and the export disagree $fraction through the pan over the clip",
            )
            frame
          }

        assertFramesDiffer(
          expected = androidExportFrame(androidFixtureComposition(), CLIP_LENGTH * PAN_FRACTIONS.first()),
          actual = drawn.first(),
          message = "the panned clip drew the frame an unpanned one draws, so the pan reached no pixel",
        )
        assertFramesDiffer(
          expected = exported.last(),
          actual = drawn.first(),
          minPsnrDb = CLIP_PAN_MIN_PSNR_DB,
          minSsim = CLIP_PAN_MIN_SSIM,
          message = "the reading at ${PAN_FRACTIONS.first()} matched the export at ${PAN_FRACTIONS.last()}",
        )
      }
    }

  @Test
  fun aPreviewOfAVideoPhotoVideoEditDrawsEverySpan() =
    contractTest { scope ->
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        val composition = androidSandwichComposition()
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val opening = engine.readback.awaitFrame(MID_GOP_POSITION).asTestFrame()
        val photo = engine.readback.awaitFrame(PHOTO_PROBE).asTestFrame()
        val closing = engine.readback.awaitFrame(PHOTO_START + PHOTO_LENGTH + MID_GOP_POSITION).asTestFrame()

        photo.centre() shouldBeCloseTo PHOTO_COLOR
        opening.centre() shouldBeNothingLike PHOTO_COLOR
        closing.centre() shouldBeNothingLike PHOTO_COLOR

        assertFramesSimilar(
          expected = opening,
          actual = closing,
          minSsim = TWO_PREVIEW_MIN_SSIM,
          message = "the two video spans of one repeated clip drew different frames",
        )
      }
    }

  @Test
  fun aPhotoOnItsOwnPreviewsAndMatchesItsExport() =
    contractTest { scope ->
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        val composition = androidPhotoOnlyComposition(listOf(Brightness(DIM)))
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val preview = engine.readback.awaitFrame(PHOTO_LENGTH * PHOTO_FRACTION)
        val frame = preview.asTestFrame()

        frame.size shouldBe FIXTURE_FRAME
        frame.centre() shouldBeNothingLike BLACK
        frame.centre() shouldBeNothingLike PHOTO_COLOR

        assertFramesSimilar(
          expected = androidExportFrame(composition, preview.presentationTime),
          actual = frame,
          minSsim = ENCODED_MIN_SSIM,
          message = "a photo-only preview and its export disagree at ${preview.presentationTime}",
        )
      }
    }

  private companion object {
    const val PAN_MIN_PSNR_DB = 34.0

    const val CLIP_PAN_MIN_PSNR_DB = 32.0
    const val CLIP_PAN_MIN_SSIM = 0.975

    const val DIM = 0.4f
    const val BRIGHT = 1.4f

    val BLACK: Triple<Int, Int, Int> = Triple(0, 0, 0)
  }
}
