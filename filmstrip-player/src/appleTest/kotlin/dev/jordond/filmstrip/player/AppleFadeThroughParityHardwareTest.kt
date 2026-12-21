package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.diff
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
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
import dev.jordond.filmstrip.test.DEFAULT_MIN_PSNR_DB
import dev.jordond.filmstrip.test.DEFAULT_MIN_SSIM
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
class AppleFadeThroughParityHardwareTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a frame read and a thumbnail inside a fade equal the export on the filter route`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit = fadeOf(appleFixtureClip(), 1.seconds)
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
        awaitContract("the fade to be presentable") { recorder.lastState.hasComposition }

        assertFadeEqualsExport(engine, edit, FILTER_POINTS, ExportSpec(), FIXTURE_FRAME.height, STRICT) {
          appleFixtureExportFrame(edit, it)
        }
      }
    }

  @Test
  fun `a frame read and a thumbnail inside a fade equal the export on the compositor route`() =
    contractTest(timeout = TIMEOUT) { scope ->
      val edit = fadeOf(appleFixture(HDR_FIXTURE), 500.milliseconds)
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
        engine.setExportSpec(MAPPED)
        engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the fade to be presentable") { recorder.lastState.hasComposition }

        assertFadeEqualsExport(
          engine,
          edit,
          COMPOSITOR_POINTS,
          MAPPED,
          SMALL_HEIGHT,
          SCALED,
        ) { mappedExportFrame(edit, it) }
      }
    }

  @Test
  fun `a paused swap inside a fade redraws the same weight on the filter route`() =
    swapTest(FILTER_POINTS.first(), appleFixtureClip(), 1.seconds, ExportSpec()) { edit, at ->
      appleFixtureExportFrame(edit, at)
    }

  @Test
  fun `a paused swap inside a fade redraws the same weight on the compositor route`() =
    swapTest(COMPOSITOR_POINTS.first(), appleFixture(HDR_FIXTURE), 500.milliseconds, MAPPED) { edit, at ->
      mappedExportFrame(edit, at)
    }

  private suspend fun assertFadeEqualsExport(
    engine: AvPlayerEngine,
    edit: Composition,
    points: List<Long>,
    spec: ExportSpec,
    thumbnailHeight: Int,
    floor: Pair<Double, Double>,
    exportFrame: suspend (Duration) -> TestFrame,
  ) {
    val source =
      platformPlayback(FilmstripBuilder()).createThumbnailSource(
        ThumbnailRequest(edit, Duration.ZERO, thumbnailHeight, REVISION, true, spec),
        CONTRACT_COMPONENTS,
      )
    val shown = mutableListOf<TestFrame>()
    points.forEach { slot ->
      val at = outputSlotTime(slot, RATE)

      val read = engine.readback.awaitFrame(at)
      val exported = exportFrame(read.presentationTime)
      assertFramesSimilar(exported, read.asTestFrame(), message = "the frame read at slot $slot")
      assertCodesClose(read.asTestFrame(), exported, "the frame read at slot $slot")
      shown += read.asTestFrame()

      val thumbnailSource = source ?: fail("no thumbnail source claimed the fade")
      val request = ThumbnailRequest(edit, at, thumbnailHeight, REVISION, precise = true, exportSpec = spec)
      val thumbnail = thumbnailSource.awaitThumbnail(request)
      try {
        val frame = TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))
        val shownExport = exportFrame(thumbnail.presentationTime)
        assertFramesSimilar(
          shownExport.scaledTo(frame.size),
          frame,
          minPsnrDb = floor.first,
          minSsim = floor.second,
          message = "the thumbnail at slot $slot",
        )
        assertCodesClose(frame, shownExport.scaledTo(frame.size), "the thumbnail at slot $slot")
      } finally {
        thumbnail.image.close()
      }
    }
    assertFramesDiffer(shown.first(), shown.last(), message = "the weight did not move across the points")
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

  private fun swapTest(
    slot: Long,
    clip: String,
    length: Duration,
    spec: ExportSpec,
    exportFrame: suspend (Composition, Duration) -> TestFrame,
  ) = contractTest(timeout = TIMEOUT) { scope ->
    val dim = fadeOf(clip, length, listOf(Brightness(DIM)))
    val bright = fadeOf(clip, length, listOf(Brightness(BRIGHT)))
    diff(dim, bright) shouldBe CompositionDiff.ParametersOnly
    val held = outputSlotTime(slot, RATE)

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
      engine.setExportSpec(spec)
      engine.awaitComposition(dim).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
      val item = engine.platformPlayer.currentItem ?: fail("the player holds no item")
      val output = bgraVideoOutput()
      item.addOutput(output as AVPlayerItemOutput)
      val completed = recorder.seekCompletions.size
      engine.seekTo(held, SeekAccuracy.Exact)
      awaitContract("the seek to $held to complete") { recorder.seekCompletions.size > completed }

      val dimmed = output.awaitFrame(item, held, "the held frame")
      assertFramesSimilar(exportFrame(dim, held), dimmed, message = "the held frame is not the dim one")
      val loads = engine.platformLoads

      engine.awaitComposition(bright).shouldBeInstanceOf<SetCompositionResult.Success>()
      val brightened = output.awaitFrame(item, held, "the held frame under the new parameters")

      assertFramesDiffer(dimmed, brightened, message = "the swap never reached the held frame")
      val exported = exportFrame(bright, held)
      assertFramesSimilar(exported, brightened, message = "the redrawn frame is not the bright one")
      assertCodesClose(brightened, exported, "the redrawn frame")
      engine.platformLoads shouldBe loads
      settle()
    }
  }

  private fun fadeOf(
    path: String,
    length: Duration,
    grading: List<EffectSpec> = emptyList(),
  ): Composition =
    compositionOf {
      clip(MediaSource.ofPath(path)) { trim(Duration.ZERO, length) }
      clip(MediaSource.ofPath(path)) {
        trim(Duration.ZERO, length)
        transitionIn(TransitionKind.FadeThrough(COLOUR), 800.milliseconds)
      }
      if (grading.isNotEmpty()) effects { grading.forEach { add(it) } }
    }

  private suspend fun mappedExportFrame(
    composition: Composition,
    position: Duration,
  ): TestFrame {
    val resolved = appleExportLowering(composition, MAPPED)
    val av = resolved.toAvComposition()
    return av.composition.readFrame(av.videoComposition, resolved.duration, position)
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
    val FILTER_POINTS = listOf(20L, 23L, 26L)
    val COMPOSITOR_POINTS = listOf(5L, 8L, 11L)
    val COLOUR = ArgbColor(0xFF000000L or (200L shl 16) or (40L shl 8) or 160L)
    val MAPPED = ExportSpec(hdr = HdrMode.ToneMapToSdr)
    val TIMEOUT = 5.minutes
    val FRAME_SLACK: Duration = 100.milliseconds
    const val HDR_FIXTURE = "android_export_hdr.mp4"
    const val SMALL_HEIGHT = 180
    val STRICT = DEFAULT_MIN_PSNR_DB to DEFAULT_MIN_SSIM
    val SCALED = 25.0 to 0.96
    const val REVISION = 7L
    const val HALF = 0.5f
    const val PARITY_CODES = 4f
    const val DIM = 0.4f
    const val BRIGHT = 1.4f
  }
}
