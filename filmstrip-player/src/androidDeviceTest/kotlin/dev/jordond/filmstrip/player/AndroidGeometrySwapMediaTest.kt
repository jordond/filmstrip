package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.compareFrames
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

class AndroidGeometrySwapMediaTest {
  @Test
  fun aRotationAppliedToALoadedEditDrawsWhatAnExportOfItWould() =
    followingEdit(
      first = androidFixtureComposition(listOf(Brightness(DIM))),
      second = androidFixtureComposition(listOf(Rotate(QUARTER), Brightness(DIM))),
      rebuilds = true,
    )

  @Test
  fun aRotationChangedToAnotherQuarterTurnDrawsWhatAnExportOfItWould() =
    followingEdit(
      first = androidFixtureComposition(listOf(Rotate(QUARTER), Brightness(DIM))),
      second = androidFixtureComposition(listOf(Rotate(THREE_QUARTERS), Brightness(DIM))),
      rebuilds = false,
    )

  @Test
  fun aRotationTakenBackOffDrawsWhatAnExportOfItWould() =
    followingEdit(
      first = androidFixtureComposition(listOf(Rotate(QUARTER), Brightness(DIM))),
      second = androidFixtureComposition(listOf(Brightness(DIM))),
      rebuilds = true,
    )

  @Test
  fun aHalfTurnAfterAQuarterTurnDrawsWhatAnExportOfItWould() =
    followingEdit(
      first = androidFixtureComposition(listOf(Rotate(QUARTER), Brightness(DIM))),
      second = androidFixtureComposition(listOf(Rotate(HALF), Brightness(DIM))),
      rebuilds = true,
    )

  @Test
  fun aFillChangedUnderALetterboxDrawsWhatAnExportOfItWould() =
    followingEdit(
      first = androidFixtureComposition(LETTERBOXED, Fill.Solid(RED)),
      second = androidFixtureComposition(LETTERBOXED, Fill.Solid(BLUE)),
      rebuilds = true,
      leavesBars = true,
    )

  @Test
  fun aFillChangedWhereTheClipCoversTheFrameDrawsWhatAnExportOfItWould() =
    followingEdit(
      first = androidFixtureComposition(listOf(Rotate(QUARTER)), Fill.Solid(RED)),
      second = androidFixtureComposition(listOf(Rotate(QUARTER)), Fill.Solid(BLUE)),
      rebuilds = false,
      leavesBars = false,
    )

  @Test
  fun aBrightnessChangedUnderARotationDrawsWhatAnExportOfItWould() =
    followingEdit(
      first = androidFixtureComposition(listOf(Rotate(QUARTER), Brightness(DIM))),
      second = androidFixtureComposition(listOf(Rotate(QUARTER), Brightness(BRIGHT))),
      rebuilds = false,
    )

  @Test
  fun everyParameterChangeReadsBackTheValueThatWasSet() =
    contractTest(timeout = BUDGET) { scope ->
      val engine =
        Media3PlayerEngine(
          parent = scope,
          context = contractContext(),
          planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
          config = PlayerConfig(),
          keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
        )
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)

        var previous: ReadbackFrame? = null
        LEVELS.forEachIndexed { step, level ->
          engine
            .awaitComposition(androidFixtureComposition(listOf(Rotate(QUARTER), Brightness(level))))
            .shouldBeInstanceOf<SetCompositionResult.Success>()
          awaitContract("step $step to be presentable") { recorder.lastState.hasComposition }

          val frame = engine.readback.awaitFrame(PROBE)
          previous?.let {
            assertFramesDiffer(
              expected = it.asTestFrame(),
              actual = frame.asTestFrame(),
              message = "step $step read back the frame step ${step - 1} drew",
            )
          }
          previous = frame
        }

        engine.platformLoads shouldBe 1
      }
    }

  @Test
  fun aRotatedEditDrawsWhatAnExportOfItWould() =
    contractTest(timeout = BUDGET) { scope ->
      val rotated = androidFixtureComposition(listOf(Rotate(QUARTER), Brightness(DIM)))
      val preview = readbackAfter(scope, rotated, null)
      preview.renderScale shouldBe 1f

      val exported = androidExportFrame(rotated, preview.presentationTime)
      if (exported.size != preview.size) {
        fail("the export is ${exported.size} at ${preview.presentationTime}, the preview ${preview.size}")
      }

      assertFramesSimilar(
        expected = exported,
        actual = preview.asTestFrame(),
        minPsnrDb = EXPORT_MIN_PSNR_DB,
        minSsim = ENCODED_MIN_SSIM,
        message = "the rotated preview and the rotated export disagree",
      )
    }

  @Test
  fun aRotationMovesTheOutputFrameThePreviewReports() =
    contractTest(timeout = BUDGET) { scope ->
      val engine =
        Media3PlayerEngine(
          parent = scope,
          context = contractContext(),
          planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
          config = PlayerConfig(),
          keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
        )
      withEngine(engine) { recorder ->
        engine
          .awaitComposition(androidFixtureComposition(listOf(Brightness(DIM))))
          .shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first preview info") { recorder.previewInfo.isNotEmpty() }
        val upright = recorder.previewInfo.last().outputSize

        engine
          .awaitComposition(androidFixtureComposition(listOf(Rotate(QUARTER), Brightness(DIM))))
          .shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the second preview info") { recorder.previewInfo.size >= 2 }
        val turned = recorder.previewInfo.last().outputSize

        turned shouldBe Size(upright.height, upright.width)
      }
    }

  private fun followingEdit(
    first: Composition,
    second: Composition,
    rebuilds: Boolean,
    leavesBars: Boolean? = null,
  ) = contractTest(timeout = BUDGET) { scope ->
    val before = readbackAfter(scope, first, null)
    val changed = readbackAfter(scope, first, second)
    val fresh = readbackAfter(scope, second, null)

    if (leavesBars != null) {
      placementOf(FIXTURE_FRAME, listOf(second.effects), fresh.size).leavesBars shouldBe leavesBars
    }

    changed.platformLoads shouldBe if (rebuilds) 2 else 1
    changed.size shouldBe fresh.size
    assertFramesSimilar(
      expected = fresh.asTestFrame(),
      actual = changed.asTestFrame(),
      minPsnrDb = MIN_PSNR_DB,
      minSsim = TWO_PREVIEW_MIN_SSIM,
      message =
        "the preview after the edit changed is not the preview a fresh load of it draws. " +
          "Against the first edit's own frame it scores ${describe(before.frame, changed.frame)}. " +
          "Read again straight after, it scores ${describe(changed.frame, changed.again)} against " +
          "the first read and ${describe(fresh.frame, changed.again)} against the fresh load",
    )
  }

  private fun describe(
    before: ReadbackFrame,
    changed: ReadbackFrame,
  ): String =
    if (before.size != changed.size) {
      "nothing, the frames are ${before.size} and ${changed.size}"
    } else {
      compareFrames(before.asTestFrame(), changed.asTestFrame()).toString()
    }

  private suspend fun readbackAfter(
    scope: CoroutineScope,
    first: Composition,
    second: Composition?,
  ): Drawn {
    val engine =
      Media3PlayerEngine(
        parent = scope,
        context = contractContext(),
        planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
        config = PlayerConfig(),
        keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
      )
    var frame: ReadbackFrame? = null
    var again: ReadbackFrame? = null
    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine.awaitComposition(first).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the first edit to be presentable") { recorder.lastState.hasComposition }
      engine.readback.awaitFrame(PROBE)

      if (second != null) {
        engine.awaitComposition(second).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the second edit to be presentable") { recorder.lastState.hasComposition }
      }
      frame = engine.readback.awaitFrame(PROBE)
      again = engine.readback.awaitFrame(PROBE)
    }
    return Drawn(
      checkNotNull(frame) { "no frame was read back" },
      checkNotNull(again) { "no second frame was read back" },
      engine.platformLoads,
    )
  }

  private class Drawn(
    val frame: ReadbackFrame,
    val again: ReadbackFrame,
    val platformLoads: Int,
  ) {
    val size get() = frame.size

    val renderScale get() = frame.renderScale

    val presentationTime get() = frame.presentationTime

    fun asTestFrame() = frame.asTestFrame()
  }

  private companion object {
    val PROBE: Duration = PROBE_POSITIONS.first()
    const val QUARTER = 90
    const val HALF = 180
    const val THREE_QUARTERS = 270
    val LETTERBOXED = listOf(Crop(AspectRatio.Square, Fit.Contain), Rotate(QUARTER))

    val LEVELS = listOf(0.4f, 1.4f, 0.4f, 1.4f, 0.4f, 1.4f)

    const val DIM = 0.4f
    const val BRIGHT = 1.4f
    val RED = ArgbColor(0xFFFF0000)
    val BLUE = ArgbColor(0xFF0000FF)

    const val MIN_PSNR_DB = 45.0

    const val EXPORT_MIN_PSNR_DB = 40.0

    val BUDGET = 5.minutes
  }
}
