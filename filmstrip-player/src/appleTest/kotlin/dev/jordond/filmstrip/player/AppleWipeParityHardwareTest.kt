package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.diff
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
import kotlinx.coroutines.CoroutineScope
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
class AppleWipeParityHardwareTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a wipe reads back and thumbnails and redraws paused as the export`() =
    contractTest(timeout = TIMEOUT) { scope -> assertParity(scope, TransitionKind.Wipe(TransitionEdge.End)) }

  @Test
  fun `a slide reads back and thumbnails and redraws paused as the export`() =
    contractTest(timeout = TIMEOUT) { scope -> assertParity(scope, TransitionKind.Slide(TransitionEdge.Top)) }

  @Test
  fun `a push reads back and thumbnails and redraws paused as the export`() =
    contractTest(timeout = TIMEOUT) { scope -> assertParity(scope, TransitionKind.Push(TransitionEdge.Bottom)) }

  private suspend fun assertParity(
    scope: CoroutineScope,
    kind: TransitionKind,
  ) {
    val dim = editOf(kind, DIM)
    val bright = editOf(kind, BRIGHT)
    diff(dim, bright) shouldBe CompositionDiff.ParametersOnly
    val window = windowOf(dim)
    val slot = window.first + (window.last - window.first + 1) / 2 - 1
    val held = outputSlotTime(slot, RATE)
    val points = pointsFor(kind)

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
      awaitContract("the $kind to become seekable") { recorder.lastState.hasComposition }

      val read = engine.readback.awaitFrame(held)
      val exportedRead = appleExportFrame(dim, read.presentationTime)
      assertFramesSimilar(exportedRead, read.asTestFrame(), message = "the $kind frame read at slot $slot")
      assertCodesClose(read.asTestFrame(), exportedRead, points, "the $kind frame read at slot $slot")

      val source =
        platformPlayback(FilmstripBuilder()).createThumbnailSource(
          ThumbnailRequest(dim, Duration.ZERO, THUMBNAIL_HEIGHT, REVISION, true, EXPORT),
          CONTRACT_COMPONENTS,
        ) ?: fail("no thumbnail source claimed the $kind")
      val request = ThumbnailRequest(dim, held, THUMBNAIL_HEIGHT, REVISION, precise = true, exportSpec = EXPORT)
      val thumbnail = source.awaitThumbnail(request)
      try {
        val frame = TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))
        val scaled = appleExportFrame(dim, thumbnail.presentationTime).scaledTo(frame.size)
        val label = "the $kind thumbnail at slot $slot"
        assertFramesSimilar(scaled, frame, minPsnrDb = SCALED_PSNR, minSsim = SCALED_SSIM, message = label)
        assertCodesClose(frame, scaled, points, label)
      } finally {
        thumbnail.image.close()
      }

      val item = engine.platformPlayer.currentItem ?: fail("the player holds no item")
      val output = bgraVideoOutput()
      item.addOutput(output as AVPlayerItemOutput)
      val completed = recorder.seekCompletions.size
      engine.seekTo(held, SeekAccuracy.Exact)
      awaitContract("the seek to $held to complete") { recorder.seekCompletions.size > completed }
      val dimmed = output.awaitFrame(item, held, "the held $kind frame")
      assertFramesSimilar(appleExportFrame(dim, held), dimmed, message = "the held $kind frame is not the dim one")
      val loads = engine.platformLoads

      engine.awaitComposition(bright).shouldBeInstanceOf<SetCompositionResult.Success>()
      val brightened = output.awaitFrame(item, held, "the held $kind frame under the new parameters")
      assertFramesDiffer(dimmed, brightened, message = "the swap never reached the held $kind frame")
      val exported = appleExportFrame(bright, held)
      assertFramesSimilar(exported, brightened, message = "the redrawn $kind frame is not the bright one")
      assertCodesClose(brightened, exported, points, "the redrawn $kind frame")
      engine.platformLoads shouldBe loads
      settle()
    }
  }

  private fun editOf(
    kind: TransitionKind,
    brightness: Float,
  ): Composition =
    compositionOf {
      clip(MediaSource.ofPath(appleFixtureClip())) { trim(Duration.ZERO, 1.seconds) }
      clip(MediaSource.ofPath(appleFixture(LONG_FIXTURE))) {
        trim(LONG_FROM, LONG_FROM + 1.seconds)
        transitionIn(kind, WINDOW)
      }
      effects { add(Brightness(brightness)) }
    }

  private suspend fun windowOf(edit: Composition): LongRange =
    appleExportLowering(edit)
      .tracks
      .first()
      .clips[1]
      .transitionIn
      ?.slots ?: fail("the plan laid no transition")

  private fun pointsFor(kind: TransitionKind): List<Pair<Float, Float>> {
    val from =
      when (kind) {
        is TransitionKind.Wipe -> kind.from
        is TransitionKind.Slide -> kind.from
        is TransitionKind.Push -> kind.from
        else -> fail("$kind has no edge")
      }
    val across = from == TransitionEdge.Start || from == TransitionEdge.End
    return if (across) listOf(NEAR to HALF, FAR to HALF) else listOf(HALF to NEAR, HALF to FAR)
  }

  private fun assertCodesClose(
    actual: TestFrame,
    expected: TestFrame,
    points: List<Pair<Float, Float>>,
    label: String,
  ) {
    points.forEach { (x, y) ->
      val read = actual.codesAt(x, y)
      val wanted = expected.codesAt(x, y)
      withClue("$label at $x $y read $read against $wanted") {
        listOf(read.red - wanted.red, read.green - wanted.green, read.blue - wanted.blue).forEach {
          (abs(it) <= PARITY_CODES).shouldBeTrue()
        }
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
    const val LONG_FIXTURE = "apple_export_long.mp4"
    const val THUMBNAIL_HEIGHT = 180
    const val SCALED_PSNR = 25.0
    const val SCALED_SSIM = 0.96
    const val REVISION = 7L
    const val HALF = 0.5f
    const val NEAR = 0.2f
    const val FAR = 0.8f
    const val PARITY_CODES = 4f
    const val DIM = 0.4f
    const val BRIGHT = 1.4f
  }
}
