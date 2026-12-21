package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.diff
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.ReadbackFrame
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.compareFrames
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

abstract class LayerParityContractTest(
  backend: ClipParityBackend,
) : ClipParityBackend by backend {
  @Test
  fun aReadInsideALayerAndOneBeforeItEqualTheExport() =
    contractTest { scope ->
      val edit = layered(HALF)
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the layered edit to be presentable") { recorder.lastState.hasComposition }

        val before = engine.readback.awaitFrame(BEFORE_LAYER)
        val inside = engine.readback.awaitFrame(INSIDE_LAYER)
        assertMatchesExport(edit, before)
        assertMatchesExport(edit, inside)
        assertFramesDiffer(before.asTestFrame(), inside.asTestFrame(), message = "the layer drew nothing")
      }
    }

  @Test
  fun aReadInsideALayerDissolvingInAndOutToBeneathEqualsTheExport() =
    contractTest { scope ->
      val edit = layerEdgeDissolve()
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the dissolving layer edit to be presentable") { recorder.lastState.hasComposition }

        val before = engine.readback.awaitFrame(BEFORE_LAYER)
        val inEdge = engine.readback.awaitFrame(IN_EDGE_MIDDLE)
        val steady = engine.readback.awaitFrame(INSIDE_LAYER)
        val outEdge = engine.readback.awaitFrame(OUT_EDGE_MIDDLE)
        assertMatchesExport(edit, inEdge)
        assertMatchesExport(edit, outEdge)
        assertFramesDiffer(before.asTestFrame(), inEdge.asTestFrame(), message = "the in edge drew no layer")
        assertFramesDiffer(steady.asTestFrame(), inEdge.asTestFrame(), message = "the in edge drew the whole layer")
        assertFramesDiffer(steady.asTestFrame(), outEdge.asTestFrame(), message = "the out edge drew the whole layer")
      }
    }

  @Test
  fun aPausedOpacityChangeRedrawsWithoutARebuild() =
    contractTest { scope ->
      val first = layered(HALF)
      diff(first, layered(THREE_QUARTERS)) shouldBe CompositionDiff.ParametersOnly
      diff(first, layered(0f)) shouldBe CompositionDiff.ParametersOnly

      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(first).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the layered edit to be presentable") { recorder.lastState.hasComposition }
        var shown = engine.readback.awaitFrame(INSIDE_LAYER)
        assertMatchesExport(first, shown)

        listOf(THREE_QUARTERS, HALF, 0f, HALF).forEach { opacity ->
          val changed = layered(opacity)
          val mark = recorder.mark()
          engine.awaitComposition(changed).shouldBeInstanceOf<SetCompositionResult.Success>()
          recorder.statesSince(mark).forEach { it.status shouldBe PlaybackStatus.Ready }
          recorder.lastState.isPlaying shouldBe false

          val redrawn = engine.readback.awaitFrame(INSIDE_LAYER)
          assertFramesDiffer(
            shown.asTestFrame(),
            redrawn.asTestFrame(),
            message = "the change to opacity $opacity reached no pixel",
          )
          assertMatchesExport(changed, redrawn)
          shown = redrawn
        }
      }
    }

  @Test
  fun aReadInsideAStillLayerEqualsTheExport() =
    contractTest { scope ->
      val edit = stillLayered(OrientedPictures.png())
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the still layer edit to be presentable") { recorder.lastState.hasComposition }

        val before = engine.readback.awaitFrame(BEFORE_LAYER)
        val inside = engine.readback.awaitFrame(INSIDE_LAYER)
        assertMatchesExport(edit, before)
        assertMatchesExport(edit, inside)
        val bare =
          exportFrame(
            compositionOf { clip(fixtureClip) { trim(Duration.ZERO, PRIMARY_LENGTH) } },
            inside.presentationTime,
          )
        assertFramesDiffer(bare, inside.asTestFrame(), message = "the still layer drew nothing")
      }
    }

  @Test
  fun aStillLayersOrientationReachesThePreview() =
    contractTest { scope ->
      val upright = stillLayered(OrientedPictures.png())
      val turned = stillLayered(OrientedPictures.taggedPng(OrientedPictures.png(), TURN_EXIF))
      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(upright).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the upright still layer to be presentable") { recorder.lastState.hasComposition }
        val straight = engine.readback.awaitFrame(INSIDE_LAYER)

        engine.awaitComposition(turned).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the turned still layer to be presentable") { recorder.lastState.hasComposition }
        val shown = engine.readback.awaitFrame(INSIDE_LAYER)

        assertMatchesExport(turned, shown)
        assertFramesDiffer(straight.asTestFrame(), shown.asTestFrame(), message = "the turn reached no pixel")
      }
    }

  protected fun stillLayered(picture: ByteArray): Composition =
    compositionOf {
      clip(fixtureClip) { trim(Duration.ZERO, PRIMARY_LENGTH) }
      track {
        start(LAYER_START)
        placement(RECT)
        clip(MediaSource.Image(ImageSource.ofBytes(picture), LAYER_LENGTH))
      }
    }

  protected fun layerEdgeDissolve(): Composition =
    compositionOf {
      clip(fixtureClip) { trim(Duration.ZERO, PRIMARY_LENGTH) }
      track {
        start(LAYER_START)
        placement(RECT)
        clip(fixtureClip) {
          trim(Duration.ZERO, LAYER_LENGTH)
          transitionIn(Transition(TransitionKind.Dissolve, LAYER_EDGE, Easing.EaseInOut))
          transitionOut(Transition(TransitionKind.Dissolve, LAYER_EDGE, Easing.EaseInOut))
        }
      }
    }

  protected fun layered(opacity: Float): Composition =
    compositionOf {
      clip(fixtureClip) { trim(Duration.ZERO, PRIMARY_LENGTH) }
      track {
        start(LAYER_START)
        placement(RECT, opacity)
        clip(fixtureClip) { trim(Duration.ZERO, LAYER_LENGTH) }
      }
    }

  private suspend fun assertMatchesExport(
    edit: Composition,
    shown: ReadbackFrame,
  ) {
    val frame = comparedPart(shown.asTestFrame())
    val sourceFrame = frameRate.period
    val halves = if (previewReadSlack > Duration.ZERO) 2 else 0
    val exported: TestFrame =
      (-halves..halves)
        .map { half -> shown.presentationTime + sourceFrame * half / 2 }
        .map { comparedPart(exportFrame(edit, it)) }
        .maxBy { compareFrames(it, frame).psnrDb }
    assertFramesSimilar(
      expected = exported,
      actual = frame,
      minPsnrDb = minPsnrDb,
      minSsim = minSsimAt(outputSlotOf(shown.presentationTime, frameRate)),
      message = "the preview and the export disagree at ${shown.presentationTime}",
    )
  }

  protected companion object {
    val PRIMARY_LENGTH = 1_500.milliseconds
    val LAYER_START = 1.seconds
    val LAYER_LENGTH = 500.milliseconds
    val BEFORE_LAYER = 500.milliseconds
    val INSIDE_LAYER = 1_250.milliseconds
    val LAYER_EDGE = 200.milliseconds
    val IN_EDGE_MIDDLE = 1_100.milliseconds
    val OUT_EDGE_MIDDLE = 1_400.milliseconds

    val RECT = NormalizedRect(0.55f, 0.1f, 0.95f, 0.4f)

    const val TURN_EXIF = 6
    const val HALF = 0.5f
    const val THREE_QUARTERS = 0.75f
  }
}
