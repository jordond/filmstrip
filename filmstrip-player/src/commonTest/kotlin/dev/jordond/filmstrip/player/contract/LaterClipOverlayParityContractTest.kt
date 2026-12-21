package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.OverlayFrame
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.effects.overlay.drawnRangeWithin
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.effects.overlay.frameWithin
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.ReadbackFrame
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.style.TextStyle
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.compareFrames
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

abstract class LaterClipOverlayParityContractTest(
  backend: ClipParityBackend,
) : ClipParityBackend by backend {
  @Test
  fun aSeekIntoASecondClipDrawsItsOverlayWhereTheSharedSamplerPutsIt() =
    contractTest { scope ->
      val fading = caption(fade(inDuration = FADE))
      val edit = editWith(fading)
      val drawnRange = fading.drawnRangeWithin(SECOND_CLIP)
      val opensOn = outputSlotOf(SECOND_CLIP.start, frameRate)
      val inFade = outputSlotTime(outputSlotOf(SECOND_CLIP.start + FADE / 2, frameRate), frameRate)
      val afterOpening = outputSlotTime(opensOn + 1, frameRate)

      val engine = createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        val shown =
          engine.framesOf(recorder, edit, "the faded caption", listOf(inFade, afterOpening))

        shown.forEach { frame ->
          val held = fading.frameWithin(drawnRange, frame.presentationTime).shouldNotBeNull().opacity
          val reference = editWith(caption(OverlayAnimation { OverlayFrame(opacity = held) }))
          val expected =
            engine.framesOf(recorder, reference, "the caption held at $held", listOf(frame.presentationTime)).single()
          assertFramesSimilar(
            expected.asTestFrame(),
            frame.asTestFrame(),
            message = "the caption at ${frame.presentationTime} is not drawn at the $held the sampler answers",
          )
        }

        val middle = shown.first()
        val whole = engine.framesOf(recorder, editWith(caption(null)), "the whole caption", listOf(inFade)).single()
        val bare = engine.framesOf(recorder, editWith(null), "the bare clips", listOf(inFade)).single()
        assertFramesDiffer(whole.asTestFrame(), middle.asTestFrame(), message = "the fade was over at $inFade")
        assertFramesDiffer(bare.asTestFrame(), middle.asTestFrame(), message = "the fade had not begun at $inFade")

        shown.forEach { frame -> assertMatchesExport(edit, frame) }
      }
    }

  private suspend fun PlayerEngine.framesOf(
    recorder: ContractRecorder,
    composition: Composition,
    name: String,
    positions: List<Duration>,
  ): List<ReadbackFrame> {
    awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
    awaitContract("$name to be presentable") { recorder.lastState.hasComposition }
    return positions.map { readback.awaitFrame(it) }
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

  private fun editWith(overlay: TextOverlay?): Composition =
    Composition(
      listOf(
        Track(
          listOf(
            Clip(fixtureClip, FIRST_CLIP),
            Clip(fixtureClip, SECOND_CLIP, effects = listOfNotNull(overlay)),
          ),
        ),
      ),
    )

  private fun caption(animation: OverlayAnimation?): TextOverlay =
    TextOverlay(text = CAPTION, style = PLATED, anchor = Anchor.Center, animation = animation)

  private companion object {
    val CLIP_LENGTH = 600.milliseconds

    val FIRST_CLIP = TimeRange.of(Duration.ZERO, CLIP_LENGTH)
    val SECOND_CLIP = TimeRange.of(CLIP_LENGTH, CLIP_LENGTH * 2)

    val FADE = 400.milliseconds

    const val CAPTION = "Later"

    val PLATED = TextStyle(fontSize = 0.2f, backgroundColor = ArgbColor(0xFF000000))
  }
}
