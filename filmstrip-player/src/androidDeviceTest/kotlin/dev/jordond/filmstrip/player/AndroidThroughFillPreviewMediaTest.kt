package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailSource
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidThroughFillPreviewMediaTest {
  private val rate = AndroidClipParity.frameRate

  @Test
  fun aReadbackAtTheMiddleOfAFadeThroughEqualsTheExportedFrame() =
    contractTest { scope ->
      val edit = edit()
      val engine = AndroidClipParity.createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the fade to be presentable") { recorder.lastState.hasComposition }

        val shown = engine.readback.awaitFrame(MIDDLE).asTestFrame()

        assertMixedLike(AndroidClipParity.exportFrame(edit, MIDDLE), shown, "the readback at $MIDDLE")
      }
    }

  @Test
  fun aThumbnailAtTheMiddleOfAFadeThroughEqualsTheExportedFrame() =
    contractTest { scope ->
      val edit = edit()
      val source =
        Media3ThumbnailSource(
          scope = scope,
          context = contractContext(),
          planner = Media3ThumbnailPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
        )

      val thumbnail = source.awaitThumbnail(ThumbnailRequest(edit, MIDDLE, FRAME.height, 1L, precise = true))
      try {
        val shown = TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))

        assertMixedLike(AndroidClipParity.exportFrame(edit, thumbnail.presentationTime), shown, "the thumbnail")
      } finally {
        thumbnail.image.close()
      }
    }

  @Test
  fun aParameterChangedWhilePausedInAFadeThroughRedrawsTheExportedMix() =
    onHeldSurfaceOf(Case.Full, { _, effects -> fadeOf(androidFixtureClip(), effects) }) { rig ->
      val slot = outSlots.first.toInt() + outSlots.count() / 2
      rig.seekAndShow(slot)

      rig.redrawnShows(slot, rig.brighter())
    }

  private suspend fun assertMixedLike(
    exported: TestFrame,
    shown: TestFrame,
    what: String,
  ) {
    val pure = AndroidClipParity.exportFrame(edit(), BEFORE).centre()
    withClue("$what sits on the clip ${pure.toList()}, so the mix is not drawn") {
      (distance(shown.centre(), pure) > 2 * TOLERANCE) shouldBe true
    }
    withClue("$what read ${shown.centre().toList()} against the export ${exported.centre().toList()}") {
      (distance(shown.centre(), exported.centre()) <= TOLERANCE) shouldBe true
    }
  }

  private suspend fun edit(): Composition {
    val grey =
      AndroidClipParity.exportedSource(
        compositionOf {
          solid(AuthoredColors.MID_GREY, 1.seconds)
          frame(OutputFrame.Fixed(FRAME))
        },
      )
    return compositionOf {
      clip(grey)
      clip(grey) { transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds) }
    }
  }

  private fun fadeOf(
    clip: MediaSource,
    effects: List<Brightness>,
  ): Composition =
    compositionOf {
      clip(clip) { trim(Duration.ZERO, 1.seconds) }
      clip(clip) {
        trim(Duration.ZERO, 1.seconds)
        transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
      }
      effects(effects)
    }

  private fun TestFrame.centre(): IntArray {
    val at = ((size.height / 2) * size.width + size.width / 2) * BYTES_PER_PIXEL
    return IntArray(RGB) { pixels[at + it].toInt() and CHANNEL_MASK }
  }

  private fun distance(
    a: IntArray,
    b: IntArray,
  ): Int = a.indices.maxOf { abs(a[it] - b[it]) }

  private suspend fun Media3ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): FrameResult.Success =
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

  private val MIDDLE: Duration get() = outputSlotTime(outSlots.first + outSlots.count() / 2, rate)

  private val BEFORE: Duration get() = outputSlotTime(outSlots.first - 2, rate)

  private val outSlots: LongRange get() = outputSlotsOf(TimeRange.of(600.milliseconds, 1.seconds), rate)

  private companion object {
    val FRAME = Size(320, 180)
    val COLOUR = ArgbColor(0xFF2060C0.toInt())
    const val TOLERANCE = 4
    const val BYTES_PER_PIXEL = 4
    const val RGB = 3
    const val CHANNEL_MASK = 0xFF
  }
}
