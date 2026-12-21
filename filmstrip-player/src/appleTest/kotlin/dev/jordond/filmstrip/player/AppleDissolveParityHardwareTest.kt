package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.diff
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.FrameResult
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
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.AVPlayerItem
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
class AppleDissolveParityHardwareTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a frame read and a thumbnail inside a dissolve equal the export`() =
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
        val source =
          platformPlayback(FilmstripBuilder()).createThumbnailSource(
            ThumbnailRequest(edit, Duration.ZERO, THUMBNAIL_HEIGHT, REVISION, true, EXPORT),
            CONTRACT_COMPONENTS,
          ) ?: fail("no thumbnail source claimed the dissolve")

        val shown =
          slots.map { slot ->
            val at = outputSlotTime(slot, RATE)
            val read = engine.readback.awaitFrame(at)
            val exported = appleExportFrame(edit, read.presentationTime)
            assertFramesSimilar(exported, read.asTestFrame(), message = "the frame read at slot $slot")
            assertCodesClose(read.asTestFrame(), exported, "the frame read at slot $slot")

            val request = ThumbnailRequest(edit, at, THUMBNAIL_HEIGHT, REVISION, precise = true, exportSpec = EXPORT)
            val thumbnail = source.awaitThumbnail(request)
            try {
              val frame =
                TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))
              val scaled = appleExportFrame(edit, thumbnail.presentationTime).scaledTo(frame.size)
              assertFramesSimilar(scaled, frame, minPsnrDb = SCALED_PSNR, minSsim = SCALED_SSIM, message = "slot $slot")
              assertCodesClose(frame, scaled, "the thumbnail at slot $slot")
            } finally {
              thumbnail.image.close()
            }
            read.asTestFrame()
          }
        assertFramesDiffer(shown.first(), shown.last(), message = "the mix did not move across the window")
      }
    }

  @Test
  fun `a thumbnail half a slot either side of a dissolve's edges is the export frame covering it`() =
    contractTest(timeout = TIMEOUT) {
      val edit = dissolveOf()
      val window = dissolveWindow(edit)
      val source =
        platformPlayback(FilmstripBuilder()).createThumbnailSource(
          ThumbnailRequest(edit, Duration.ZERO, THUMBNAIL_HEIGHT, REVISION, true, EXPORT),
          CONTRACT_COMPONENTS,
        ) ?: fail("no thumbnail source claimed the dissolve")

      listOf(window.first, window.last + 1).forEach { edge ->
        listOf(-JUST_UNDER_HALF_SLOT, JUST_UNDER_HALF_SLOT).forEach { offset ->
          val at = outputSlotTime(edge, RATE) + offset
          val covering = outputSlotOf(at, RATE).let { if (outputSlotTime(it, RATE) > at) it - 1 else it }
          val request = ThumbnailRequest(edit, at, THUMBNAIL_HEIGHT, REVISION, precise = true, exportSpec = EXPORT)
          val thumbnail = source.awaitThumbnail(request)
          try {
            val frame = TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))
            val scaled = appleExportFrame(edit, outputSlotTime(covering, RATE)).scaledTo(frame.size)
            val label = "the thumbnail at $at against slot $covering"
            assertFramesSimilar(scaled, frame, minPsnrDb = SCALED_PSNR, minSsim = SCALED_SSIM, message = label)
            assertCodesClose(frame, scaled, label)
          } finally {
            thumbnail.image.close()
          }
        }
      }
    }

  @Test
  fun `an exact seek into a dissolve shows the export frame`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit = dissolveOf()
      val held = outputSlotTime(dissolveSlots(edit)[1], RATE)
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

        val frame = output.awaitFrame(item, held, "the mixed frame")
        val exported = appleExportFrame(edit, held)
        assertFramesSimilar(exported, frame, message = "the frame after the seek")
        assertCodesClose(frame, exported, "the frame after the seek")
        settle()
      }
    }

  @Test
  fun `a relaxed seek into a dissolve shows the export frame where it reports landing`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit = dissolveOf()
      val target = outputSlotTime(dissolveSlots(edit)[1], RATE)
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
        engine.seekTo(target, SeekAccuracy.Nearest)
        awaitContract("the relaxed seek to $target to complete") { recorder.seekCompletions.size > completed }

        val landed = recorder.seekCompletions[completed].position
        val frame = output.awaitFrame(item, landed, "the frame the seek landed on")
        val exported = appleExportFrame(edit, landed)
        assertFramesSimilar(exported, frame, message = "the frame shown at $landed")
        assertCodesClose(frame, exported, "the frame shown at $landed")
        settle()
      }
    }

  @Test
  fun `a paused swap inside a dissolve redraws the mixed frame`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val dim = dissolveOf(DIM)
      val bright = dissolveOf(BRIGHT)
      diff(dim, bright) shouldBe CompositionDiff.ParametersOnly
      val held = outputSlotTime(dissolveSlots(dim)[1], RATE)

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
        engine.awaitComposition(dim).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val item = engine.platformPlayer.currentItem ?: fail("the player holds no item")
        val output = bgraVideoOutput()
        item.addOutput(output as AVPlayerItemOutput)
        val completed = recorder.seekCompletions.size
        engine.seekTo(held, SeekAccuracy.Exact)
        awaitContract("the seek to $held to complete") { recorder.seekCompletions.size > completed }

        val dimmed = output.awaitFrame(item, held, "the held frame")
        assertFramesSimilar(appleExportFrame(dim, held), dimmed, message = "the held frame is not the dim one")
        val loads = engine.platformLoads

        engine.awaitComposition(bright).shouldBeInstanceOf<SetCompositionResult.Success>()
        val brightened = output.awaitFrame(item, held, "the held frame under the new parameters")

        assertFramesDiffer(dimmed, brightened, message = "the swap never reached the held frame")
        val exported = appleExportFrame(bright, held)
        assertFramesSimilar(exported, brightened, message = "the redrawn frame is not the bright one")
        assertCodesClose(brightened, exported, "the redrawn frame")
        engine.platformLoads shouldBe loads
        settle()
      }
    }

  private fun dissolveOf(brightness: Float? = null): Composition =
    compositionOf {
      clip(MediaSource.ofPath(appleFixtureClip())) { trim(Duration.ZERO, 1.seconds) }
      clip(MediaSource.ofPath(appleFixture(LONG_FIXTURE))) {
        trim(LONG_FROM, LONG_FROM + 1.seconds)
        transitionIn(TransitionKind.Dissolve, WINDOW)
      }
      if (brightness != null) effects { add(Brightness(brightness)) }
    }

  private suspend fun dissolveWindow(edit: Composition): LongRange =
    appleExportLowering(edit)
      .tracks
      .first()
      .clips[1]
      .transitionIn
      ?.slots ?: fail("the plan laid no dissolve")

  private suspend fun dissolveSlots(edit: Composition): List<Long> {
    val range = dissolveWindow(edit)
    val count = range.last - range.first + 1
    return listOf(range.first + count / 4 - 1, range.first + count / 2 - 1, range.first + count * 3 / 4 - 1)
  }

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

  private suspend fun AVPlayerItemVideoOutput.awaitFrame(
    item: AVPlayerItem,
    held: Duration,
    what: String,
  ): TestFrame {
    var frame: TestFrame? = null
    awaitContract("$what to reach the output") {
      val time = item.currentTime()
      if (hasNewPixelBufferForItemTime(time)) frame = heldFrameAt(time, held)
      frame != null
    }
    return frame ?: fail("no frame for $what")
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
    val LONG_FROM = 3.seconds
    val TIMEOUT = 5.minutes
    val FRAME_SLACK: Duration = 17.milliseconds
    val JUST_UNDER_HALF_SLOT: Duration = outputSlotTime(1, RATE) / 2 - 1.milliseconds
    const val LONG_FIXTURE = "apple_export_long.mp4"
    const val THUMBNAIL_HEIGHT = 180
    const val SCALED_PSNR = 25.0
    const val SCALED_SSIM = 0.96
    const val REVISION = 7L
    const val HALF = 0.5f
    const val PARITY_CODES = 4f
    const val DIM = 0.4f
    const val BRIGHT = 1.4f
  }
}
