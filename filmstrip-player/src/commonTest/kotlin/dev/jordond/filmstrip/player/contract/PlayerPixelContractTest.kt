package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.diff
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.ReadbackFrame
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.test.DEFAULT_MIN_PSNR_DB
import dev.jordond.filmstrip.test.DEFAULT_MIN_SSIM
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration

abstract class PlayerPixelContractTest {
  protected abstract fun createEngine(scope: CoroutineScope): PlayerEngine

  protected abstract val fixture: PixelFixture

  protected abstract suspend fun exportFrame(
    composition: Composition,
    position: Duration,
  ): TestFrame

  protected open val minPsnrDb: Double get() = DEFAULT_MIN_PSNR_DB

  protected open val minSsim: Double get() = DEFAULT_MIN_SSIM

  @Test
  fun aReadbackMatchesTheExportAtTheSameCompositionTime() =
    contractTest { scope ->
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(fixture.composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        for (position in fixture.positions) {
          val preview = engine.readback.awaitFrame(position)
          preview.renderScale shouldBe 1f

          val exported = exportFrame(fixture.composition, preview.presentationTime)
          if (exported.size != preview.size) {
            fail("The export is ${exported.size} at ${preview.presentationTime}, the preview ${preview.size}.")
          }

          assertFramesSimilar(
            expected = exported,
            actual = preview.asTestFrame(),
            minPsnrDb = minPsnrDb,
            minSsim = minSsim,
            message = "the preview and the export disagree at ${preview.presentationTime}",
          )
        }
      }
    }

  @Test
  fun aParameterChangeRedrawsWithoutRestartingPlayback() =
    contractTest { scope ->
      diff(fixture.composition, fixture.parameterChanged) shouldBe CompositionDiff.ParametersOnly

      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(fixture.composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val probe = fixture.positions.first()
        engine.seekTo(probe, SeekAccuracy.Exact)
        awaitContract("the probe seek to land") { recorder.seekCompletions.isNotEmpty() }
        val before = engine.readback.awaitFrame(probe)

        engine.play()
        awaitContract("the playhead to advance past the probe") {
          recorder.lastState.isPlaying && (recorder.playhead ?: Duration.ZERO) > probe
        }

        val mark = recorder.mark()
        val playheadBefore = recorder.playhead ?: Duration.ZERO
        engine.awaitComposition(fixture.parameterChanged).shouldBeInstanceOf<SetCompositionResult.Success>()

        recorder.statesSince(mark).forEach { it.status shouldBe PlaybackStatus.Ready }
        recorder.lastState.playWhenReady shouldBe true
        ((recorder.playhead ?: Duration.ZERO) >= playheadBefore) shouldBe true

        engine.pause()
        val after = engine.readback.awaitFrame(probe)
        assertFramesDiffer(
          expected = before.asTestFrame(),
          actual = after.asTestFrame(),
          message = "the parameter change reached no pixel at $probe",
        )
      }
    }

  @Test
  fun aFrameChangeDrawsAtTheNewFrameAndMatchesTheExport() =
    contractTest { scope ->
      val framed = fixture.composition.withFrame(OutputFrame.Fixed(SWAPPED_FRAME))
      diff(fixture.composition, framed) shouldBe CompositionDiff.ParametersOnly

      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(fixture.composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val probe = fixture.positions.first()
        engine.readback.awaitFrame(probe).size shouldNotBe SWAPPED_FRAME

        engine.awaitComposition(framed).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the edit to finish") { recorder.lastState.status == PlaybackStatus.Ready }

        val preview = engine.readback.awaitFrame(probe)
        preview.size shouldBe SWAPPED_FRAME
        recorder.previewInfo.last().outputSize shouldBe SWAPPED_FRAME
        assertFramesSimilar(
          expected = exportFrame(framed, preview.presentationTime),
          actual = preview.asTestFrame(),
          minPsnrDb = minPsnrDb,
          minSsim = minSsim,
          message = "the preview and the export of the new frame disagree at ${preview.presentationTime}",
        )
      }
    }

  private companion object {
    val SWAPPED_FRAME = Size(640, 480)
  }
}

class PixelFixture(
  val composition: Composition,
  val parameterChanged: Composition,
  val positions: List<Duration>,
)

internal fun ReadbackFrame.asTestFrame(): TestFrame = TestFrame(pixels, size)
