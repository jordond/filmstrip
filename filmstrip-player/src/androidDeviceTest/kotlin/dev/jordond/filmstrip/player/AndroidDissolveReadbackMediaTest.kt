package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailSource
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.eightBitFrameCodesCovering
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidDissolveReadbackMediaTest {
  private val rate = AndroidClipParity.frameRate

  @BeforeTest
  fun needsTheRoute() {
    assumeTwoClipsMix()
  }

  @Test
  fun aReadbackAcrossADissolveEqualsTheExportedFrameAndAPausedSeekLandsOnIt() =
    assertSeeksAcross(edit(), cut(OUTGOING_LENGTH))

  @Test
  fun aSlowerSourceAcrossADissolveLandsEachPausedSeekOnTheExportedFrame() =
    assertSeeksAcross(slowerEdit(), cut(OUTGOING_LENGTH, androidFixture(INCOMING_NAME), INCOMING_START))

  @Test
  fun aSlowerSourceAcrossADissolvePlaysToTheEnd() =
    contractTest { scope ->
      val engine = AndroidClipParity.createEngine(scope)
      withEngine(engine) { recorder ->
        engine.awaitComposition(slowerEdit()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the dissolve to be presentable") { recorder.lastState.hasComposition }

        engine.play()
        awaitContract("playback to reach the end") { recorder.events.any { it is PlaybackEvent.Ended } }
      }
    }

  private fun assertSeeksAcross(
    edit: Composition,
    outgoing: Composition,
  ) = contractTest { scope ->
    val engine = AndroidClipParity.createEngine(scope)
    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the dissolve to be presentable") { recorder.lastState.hasComposition }

      positions.forEach { (share, at) ->
        val mark = recorder.events.size
        engine.seekTo(at, SeekAccuracy.Exact)
        awaitContract("the seek to $share of the window to land") {
          recorder.events.drop(mark).any { it is PlaybackEvent.SeekCompleted }
        }
        recorder.events
          .drop(mark)
          .first { it is PlaybackEvent.SeekCompleted }
          .shouldBeInstanceOf<PlaybackEvent.SeekCompleted>()
          .position shouldBe at

        val read = engine.readback.awaitFrame(at)
        read.presentationTime shouldBe at

        assertMixed(
          exportFrame(edit, at),
          read.asTestFrame(),
          exportFrame(outgoing, at),
          "the readback at $share of the window",
        )
      }
    }
  }

  @Test
  fun aThumbnailAcrossADissolveEqualsTheExportedFrame() =
    contractTest { scope ->
      val edit = edit()
      val source =
        Media3ThumbnailSource(
          scope = scope,
          context = contractContext(),
          planner = Media3ThumbnailPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
        )

      positions.forEach { (share, at) ->
        val thumbnail = source.awaitThumbnail(ThumbnailRequest(edit, at, FRAME.height, 1L, precise = true))
        try {
          thumbnail.presentationTime shouldBe at
          val shown = TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))

          assertMixed(
            exportFrame(edit, at),
            shown,
            exportFrame(cut(OUTGOING_LENGTH), at),
            "the thumbnail at $share of the window",
          )
        } finally {
          thumbnail.image.close()
        }
      }
    }

  private fun assertMixed(
    exported: TestFrame,
    shown: TestFrame,
    outgoing: TestFrame,
    what: String,
  ) {
    withClue("$what: the export must not be the outgoing clip alone") {
      meanDistance(exported, outgoing) shouldBeGreaterThan APART
    }
    withClue("$what against the export") {
      meanDistance(shown, exported) shouldBeLessThan MEAN_TOLERANCE
    }
  }

  private fun meanDistance(
    a: TestFrame,
    b: TestFrame,
  ): Double {
    a.size shouldBe b.size
    var sum = 0L
    var count = 0L
    for (pixel in 0 until a.size.width * a.size.height) {
      for (channel in 0 until RGB) {
        val at = pixel * BYTES_PER_PIXEL + channel
        sum += abs((a.pixels[at].toInt() and CHANNEL_MASK) - (b.pixels[at].toInt() and CHANNEL_MASK))
        count++
      }
    }
    return sum.toDouble() / count
  }

  private val window: LongRange
    get() = outputSlotsOf(TimeRange.of(OUTGOING_LENGTH - TRANSITION, OUTGOING_LENGTH), rate)

  private val positions: List<Pair<String, Duration>>
    get() =
      SHARES.map { (name, quarters) ->
        name to outputSlotTime(window.first + window.count() * quarters / QUARTERS, rate)
      }

  private fun slowerEdit(): Composition =
    edit(androidFixture(INCOMING_NAME), INCOMING_START, androidFixture(SLOWER_NAME), Duration.ZERO)

  private fun edit(
    outgoing: MediaSource = androidFixtureClip(),
    outgoingStart: Duration = Duration.ZERO,
    incoming: MediaSource = androidFixture(INCOMING_NAME),
    start: Duration = INCOMING_START,
  ): Composition =
    compositionOf {
      clip(outgoing) { trim(outgoingStart, outgoingStart + OUTGOING_LENGTH) }
      clip(incoming) {
        trim(start, start + OUTGOING_LENGTH)
        transitionIn(Transition(TransitionKind.Dissolve, TRANSITION, Easing.Linear))
      }
      frame(OutputFrame.Fixed(FRAME))
    }

  private fun cut(
    length: Duration,
    source: MediaSource = androidFixtureClip(),
    start: Duration = Duration.ZERO,
  ): Composition =
    compositionOf {
      clip(source) { trim(start, start + length) }
      frame(OutputFrame.Fixed(FRAME))
    }

  private suspend fun exportFrame(
    edit: Composition,
    position: Duration,
  ): TestFrame {
    val spec =
      ExportSpec(videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE))
        .withFrameRate(rate)
        .withKeyFrameInterval(outputSlotTime(1, rate))
    val file = export(edit, spec)
    val codes = eightBitFrameCodesCovering(file, position)
    withClue("the export must come back at the frame's own size, the encoder took another") {
      codes.size shouldBe FRAME
    }
    return codes.toLimitedRangeFrame(limitedRangeMatrixOf(file))
  }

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

  private companion object {
    val FRAME = Size(320, 180)
    val OUTGOING_LENGTH = 1.seconds
    val TRANSITION = 400.milliseconds
    val INCOMING_START = 3.seconds
    const val INCOMING_NAME = "apple_export_long.mp4"
    const val SLOWER_NAME = "android_export_24fps.mp4"
    val SHARES = listOf("a quarter" to 1, "a half" to 2, "three quarters" to 3)
    const val QUARTERS = 4
    const val MEAN_TOLERANCE = 3.0
    const val APART = 6.0
    const val BYTES_PER_PIXEL = 4
    const val RGB = 3
    const val CHANNEL_MASK = 0xFF
  }
}
