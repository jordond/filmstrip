package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.player.contract.PixelFixture
import dev.jordond.filmstrip.player.contract.PlayerPixelContractTest
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.AvPreviewPlanner
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlin.test.Test
import kotlin.time.Duration

class ApplePixelContractHardwareTest : PlayerPixelContractTest() {
  init {
    pumpMainRunLoopDuringContracts()
  }

  override fun createEngine(scope: CoroutineScope): PlayerEngine =
    AvPlayerEngine(
      parent = scope,
      planner = AvPreviewPlanner(CONTRACT_COMPONENTS),
      config = PlayerConfig(),
      muted = true,
      keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
    )

  override val fixture: PixelFixture =
    PixelFixture(
      composition = appleFixtureComposition(listOf(Brightness(DIM))),
      parameterChanged = appleFixtureComposition(listOf(Brightness(BRIGHT))),
      positions = PROBE_POSITIONS,
    )

  override suspend fun exportFrame(
    composition: Composition,
    position: Duration,
  ): TestFrame = appleFixtureExportFrame(composition, position)

  @Test
  fun `a capped preview breaks its lines where the export does`() =
    contractTest { scope ->
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        val composition = appleFixtureComposition(listOf(TextOverlay(CAPTION, CAPTION_STYLE)))
        engine.setQualityPolicy(PreviewQualityPolicy.CapHeight(CAP_HEIGHT))
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val preview = engine.readback.awaitFrame(PROBE_POSITIONS.first())
        preview.size.height shouldBe CAP_HEIGHT
        preview.renderScale shouldBe CAP_FRACTION

        val exported = appleFixtureExportFrame(composition, preview.presentationTime)
        exported.size shouldBe FIXTURE_FRAME

        assertFramesSimilar(
          expected = exported.scaledTo(preview.size),
          actual = preview.asTestFrame(),
          minPsnrDb = CAPTION_MIN_PSNR_DB,
          minSsim = CAPTION_MIN_SSIM,
          message = "the capped preview wrapped the caption differently to the export",
        )
      }
    }

  @Test
  fun `a preview inside a photo's span matches the export`() =
    contractTest { scope ->
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        val composition = applePhotoComposition()
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val preview = engine.readback.awaitFrame(CLIP_LENGTH + PHOTO_LENGTH * PHOTO_FRACTION)
        val frame = preview.asTestFrame()

        frame.centre() shouldBeCloseTo PHOTO_COLOR

        assertFramesSimilar(
          expected = appleExportFrame(composition, preview.presentationTime),
          actual = frame,
          message = "the preview and the export disagree inside the photo at ${preview.presentationTime}",
        )
      }
    }

  @Test
  fun `a pan over a photo previews the way it exports`() =
    contractTest { scope ->
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        val composition = applePannedPhotoComposition()
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val exported = mutableListOf<TestFrame>()
        val drawn =
          PAN_FRACTIONS.map { fraction ->
            val preview = engine.readback.awaitFrame(CLIP_LENGTH + PHOTO_LENGTH * fraction)
            val frame = preview.asTestFrame()
            val export = appleExportFrame(composition, preview.presentationTime)
            exported += export

            assertFramesSimilar(
              expected = export,
              actual = frame,
              minPsnrDb = PAN_MIN_PSNR_DB,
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
          message = "the reading at ${PAN_FRACTIONS.first()} matched the export at ${PAN_FRACTIONS.last()}",
        )
      }
    }

  private companion object {
    const val DIM = 0.4f
    const val BRIGHT = 1.4f

    const val CAPTION_MIN_PSNR_DB = 25.0
    const val CAPTION_MIN_SSIM = 0.96

    const val PAN_MIN_PSNR_DB = 34.0
  }
}
