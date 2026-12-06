package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalFilmstripApi::class)
class JvmTransitionParityMediaTest {
  @Test
  fun `a frame read and a thumbnail inside a fade through equal the export`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit =
        compositionOf {
          clip(MediaSource.ofPath(jvmFixtureClip())) { trim(Duration.ZERO, LENGTH) }
          clip(MediaSource.ofPath(jvmFixtureClip())) {
            trim(Duration.ZERO, LENGTH)
            transitionIn(TransitionKind.FadeThrough(COLOUR), FADE)
          }
        }
      assertEqualsExport(edit, listOf(21L, 27L, 36L), scope)
    }

  @Test
  fun `a frame read and a thumbnail inside a last clip's fade out equal the export`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit =
        compositionOf {
          clip(MediaSource.ofPath(jvmFixtureClip())) {
            trim(Duration.ZERO, CLIP_LENGTH)
            transitionOut(TransitionKind.FadeThrough(COLOUR), FADE)
          }
        }
      assertEqualsExport(edit, listOf(35L, 39L, 43L), scope)
    }

  private suspend fun assertEqualsExport(
    edit: Composition,
    slots: List<Long>,
    scope: CoroutineScope,
  ) {
    val engine = JvmClipParity.createEngine(scope)
    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the fade to be presentable") { recorder.lastState.hasComposition }
      val source =
        createThumbnailSource(
          ThumbnailRequest(edit, Duration.ZERO, FIXTURE_FRAME.height, REVISION, precise = true),
          CONTRACT_COMPONENTS,
        ) ?: fail("no thumbnail source claimed the fade")

      val shown = mutableListOf<TestFrame>()
      slots.forEach { slot ->
        val at = outputSlotTime(slot, FIXTURE_RATE)

        val read = engine.readback.awaitFrame(at)
        val exported = jvmExportFrame(edit, read.presentationTime)
        assertFramesSimilar(
          exported,
          read.asTestFrame(),
          ENCODED_MIN_PSNR_DB,
          ENCODED_MIN_SSIM,
          "the frame read at $slot",
        )
        assertCentreClose(read.asTestFrame(), exported, "the frame read at slot $slot")
        shown += read.asTestFrame()

        val request = ThumbnailRequest(edit, at, FIXTURE_FRAME.height, REVISION, precise = true)
        val thumbnail = source.awaitThumbnail(request)
        try {
          val frame = TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))
          val written = jvmExportFrame(edit, thumbnail.presentationTime)
          assertFramesSimilar(written, frame, ENCODED_MIN_PSNR_DB, ENCODED_MIN_SSIM, "the thumbnail at slot $slot")
          assertCentreClose(frame, written, "the thumbnail at slot $slot")
        } finally {
          thumbnail.image.close()
        }
      }
      assertFramesDiffer(shown.first(), shown.last(), message = "the weight did not move across the slots")
    }
  }

  private fun assertCentreClose(
    actual: TestFrame,
    expected: TestFrame,
    label: String,
  ) {
    val at = (actual.size.height / 2 * actual.size.width + actual.size.width / 2) * CHANNELS
    withClue(label) {
      repeat(RGB) { channel ->
        val read = actual.pixels[at + channel].toInt() and BYTE_MASK
        val wanted = expected.pixels[at + channel].toInt() and BYTE_MASK
        withClue("channel $channel read $read against $wanted") { (abs(read - wanted) <= PARITY_CODES).shouldBeTrue() }
      }
    }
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
    val LENGTH = 1_000.milliseconds
    val FADE = 800.milliseconds
    val COLOUR = ArgbColor(0xFF000000L or (200L shl 16) or (40L shl 8) or 160L)
    val TIMEOUT = 5.minutes
    const val REVISION = 9L
    const val CHANNELS = 4
    const val RGB = 3
    const val BYTE_MASK = 0xFF
    const val PARITY_CODES = 6
  }
}
