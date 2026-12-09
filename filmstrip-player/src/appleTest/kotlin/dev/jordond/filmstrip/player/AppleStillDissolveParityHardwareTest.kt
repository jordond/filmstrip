package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.settle
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.AvPreviewPlanner
import dev.jordond.filmstrip.player.internal.bgraVideoOutput
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.AVPlayerItemOutput
import platform.AVFoundation.AVPlayerItemVideoOutput
import platform.AVFoundation.addOutput
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.CoreMedia.CMTime
import platform.CoreVideo.CVPixelBufferRelease
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleStillDissolveParityHardwareTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a frame read in the middle of a still dissolve equals the export`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit = dissolveOf()
      val slots = dissolveSlots(edit)
      val engine =
        AvPlayerEngine(
          scope,
          AvPreviewPlanner(CONTRACT_COMPONENTS),
          PlayerConfig(),
          muted = true,
          keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
        )
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the dissolve to be presentable") { recorder.lastState.hasComposition }

        val shown =
          listOf(slots.first, slots.middle, slots.last).map { slot ->
            val read = engine.readback.awaitFrame(outputSlotTime(slot, RATE))
            val exported = appleFixtureExportFrame(edit, read.presentationTime)
            assertFramesSimilar(exported, read.asTestFrame(), message = "the frame read at slot $slot")
            assertCodesClose(read.asTestFrame(), exported, "the frame read at slot $slot")
            read.asTestFrame()
          }
        assertFramesDiffer(shown.first(), shown.last(), message = "the mix did not move across the window")
      }
    }

  @Test
  fun `a seek to the middle of a still dissolve shows the export frame`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit = dissolveOf()
      val held = outputSlotTime(dissolveSlots(edit).middle, RATE)
      val engine =
        AvPlayerEngine(
          scope,
          AvPreviewPlanner(CONTRACT_COMPONENTS),
          PlayerConfig(),
          muted = true,
          keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
        )
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val item = engine.platformPlayer.currentItem ?: fail("the player holds no item")
        val output = bgraVideoOutput()
        item.addOutput(output as AVPlayerItemOutput)
        val completed = recorder.seekCompletions.size
        engine.seekTo(held, SeekAccuracy.Exact)
        awaitContract("the seek to $held to complete") { recorder.seekCompletions.size > completed }

        var shown: TestFrame? = null
        awaitContract("the mixed frame to reach the output") {
          val time = item.currentTime()
          if (output.hasNewPixelBufferForItemTime(time)) shown = output.heldFrameAt(time, held)
          shown != null
        }
        val frame = shown ?: fail("no frame at $held")
        val exported = appleFixtureExportFrame(edit, held)
        assertFramesSimilar(exported, frame, message = "the frame after the seek")
        assertCodesClose(frame, exported, "the frame after the seek")
        settle()
      }
    }

  @Test
  fun `a thumbnail in the middle of a still dissolve equals the export`() =
    contractTest(timeout = TIMEOUT) {
      val edit = dissolveOf()
      val slots = dissolveSlots(edit)
      val source =
        platformPlayback(FilmstripBuilder()).createThumbnailSource(
          ThumbnailRequest(edit, Duration.ZERO, THUMBNAIL_HEIGHT, REVISION, true, EXPORT),
          CONTRACT_COMPONENTS,
        ) ?: fail("no thumbnail source claimed the dissolve")

      val shown =
        listOf(slots.first, slots.middle, slots.last).map { slot ->
          val request =
            ThumbnailRequest(
              edit,
              outputSlotTime(slot, RATE),
              THUMBNAIL_HEIGHT,
              REVISION,
              precise = true,
              exportSpec = EXPORT,
            )
          val thumbnail = source.awaitThumbnail(request)
          try {
            val frame = TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))
            val exported = appleFixtureExportFrame(edit, thumbnail.presentationTime).scaledTo(frame.size)
            assertFramesSimilar(exported, frame, minPsnrDb = SCALED_PSNR, minSsim = SCALED_SSIM, message = "slot $slot")
            assertCodesClose(frame, exported, "the thumbnail at slot $slot")
            frame
          } finally {
            thumbnail.image.close()
          }
        }
      assertFramesDiffer(shown.first(), shown.last(), message = "the mix did not move across the window")
    }

  private fun dissolveOf(): Composition =
    compositionOf {
      clip(MediaSource.ofPath(appleFixtureClip())) { trim(Duration.ZERO, 1.seconds) }
      image(ImageSource.ofPath(applePhotoFile()), 1.seconds) { transitionIn(TransitionKind.Dissolve, WINDOW) }
    }

  private suspend fun dissolveSlots(edit: Composition): Slots {
    val range =
      appleExportLowering(edit)
        .tracks
        .first()
        .clips[1]
        .transitionIn
        ?.slots ?: fail("the plan laid no dissolve")
    val count = range.last - range.first + 1
    return Slots(range.first + QUARTER_OFFSET, range.first + count / 2 - 1, range.last - QUARTER_OFFSET)
  }

  private class Slots(
    val first: Long,
    val middle: Long,
    val last: Long,
  )

  private fun assertCodesClose(
    actual: TestFrame,
    expected: TestFrame,
    label: String,
  ) {
    val read = actual.codesAt(HALF, HALF)
    val wanted = expected.codesAt(HALF, HALF)
    withClue("$label read $read against $wanted") {
      listOf(read.red - wanted.red, read.green - wanted.green, read.blue - wanted.blue).forEach {
        (abs(it) <= PARITY_CODES).shouldBeTrue()
      }
    }
  }

  private fun AVPlayerItemVideoOutput.heldFrameAt(
    time: CValue<CMTime>,
    held: Duration,
  ): TestFrame? =
    memScoped {
      val display = alloc<CMTime>()
      val buffer = copyPixelBufferForItemTime(time, itemTimeForDisplay = display.ptr) ?: return null
      try {
        val shown = display.readValue().toDuration()
        buffer.bgraToTestFrame().takeIf { (shown - held).absoluteValue < FRAME_SLACK }
      } finally {
        CVPixelBufferRelease(buffer)
      }
    }

  private suspend fun ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): FrameResult.Success =
    awaitStep("a thumbnail at ${request.position}") {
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
    }

  private companion object {
    val RATE = FrameRate.of(30)
    val EXPORT = ExportSpec()
    val WINDOW = 800.milliseconds
    val TIMEOUT = 5.minutes
    val FRAME_SLACK: Duration = 100.milliseconds
    const val QUARTER_OFFSET = 5L
    const val THUMBNAIL_HEIGHT = 180
    const val SCALED_PSNR = 25.0
    const val SCALED_SSIM = 0.96
    const val REVISION = 7L
    const val HALF = 0.5f
    const val PARITY_CODES = 4f
  }
}
