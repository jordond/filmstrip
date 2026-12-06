package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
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
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.compareFrames
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidClipSpeedPreviewMediaTest {
  @Test
  fun aSeekIntoAClipAtSpeedLandsOnItsSlotAndShowsTheSourceFrameTheOffsetReaches() =
    contractTest { scope ->
      val subject = AndroidEngineUnderTest(scope)
      val moving = movingSource()
      withEngine(subject.engine) { recorder ->
        CASES.forEach { (speed, target) ->
          val landing =
            outputSlotTime(outputSlotOf(target, FrameRate.of(FIXTURE_FRAME_RATE)), FrameRate.of(FIXTURE_FRAME_RATE))

          subject.engine.awaitComposition(reference(moving)).shouldBeInstanceOf<SetCompositionResult.Success>()
          awaitContract("the plain clip to be presentable") { recorder.lastState.hasComposition }
          val reached =
            subject.engine.readback
              .awaitFrame(sourceFrameShownAt(target, speed))
              .asTestFrame()
          val unmoved =
            subject.engine.readback
              .awaitFrame(landing)
              .asTestFrame()
          reached.assertUnlike(unmoved, speed)

          subject.engine.awaitComposition(composition(moving, speed)).shouldBeInstanceOf<SetCompositionResult.Success>()
          awaitContract("the clip at $speed to be presentable") { recorder.lastState.hasComposition }
          val mark = recorder.events.size
          subject.engine.seekTo(target, SeekAccuracy.Exact)
          awaitContract("the seek to land") {
            recorder.events.drop(mark).any { it is PlaybackEvent.SeekCompleted }
          }
          recorder.events
            .drop(mark)
            .first { it is PlaybackEvent.SeekCompleted }
            .shouldBeInstanceOf<PlaybackEvent.SeekCompleted>()
            .position shouldBe landing

          val shown =
            subject.engine.readback
              .awaitFrame(landing)
              .asTestFrame()
          assertFramesSimilar(reached, shown, message = "the preview at $speed against the source frame it reaches")
        }
      }
    }

  @Test
  fun aThumbnailInsideAClipAtSpeedReadsTheSourceFrameTheOffsetReaches() =
    contractTest { scope ->
      val source = source(scope)
      val moving = movingSource()
      CASES.forEachIndexed { index, (speed, target) ->
        val revision = REVISION + index * 3
        val reached = source.frameAt(reference(moving), sourceLengthOf(target, speed), revision)
        val unmoved = source.frameAt(reference(moving), target, revision + 1)
        reached.assertUnlike(unmoved, speed)

        val shown = source.frameAt(composition(moving, speed), target, revision + 2)
        assertFramesSimilar(reached, shown, message = "the thumbnail at $speed against the source frame it reaches")
      }
    }

  private fun TestFrame.assertUnlike(
    other: TestFrame,
    speed: Double,
  ) {
    val comparison = compareFrames(this, other)
    withClue("the source frames apart at $speed read ${comparison.psnrDb} dB, so the picture barely moves there") {
      (comparison.psnrDb < MOVED_BELOW_PSNR_DB).shouldBeTrue()
    }
  }

  private fun source(scope: CoroutineScope): ThumbnailSource =
    Media3ThumbnailSource(
      scope = scope,
      context = contractContext(),
      planner = Media3ThumbnailPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
    )

  private suspend fun ThumbnailSource.frameAt(
    composition: Composition,
    position: Duration,
    revision: Long,
  ): TestFrame {
    val request = ThumbnailRequest(composition, position, FIXTURE_FRAME.height, revision, precise = true)
    val thumbnail =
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
    return try {
      TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))
    } finally {
      thumbnail.image.close()
    }
  }

  private fun sourceFrameShownAt(
    target: Duration,
    speed: Double,
  ): Duration {
    val slot = outputSlotOf(target, FrameRate.of(FIXTURE_FRAME_RATE))
    val frames =
      (0 until outputSlotOf(CLIP_LENGTH, FrameRate.of(FIXTURE_FRAME_RATE))).map {
        outputSlotTime(it, FrameRate.of(FIXTURE_FRAME_RATE))
      }
    val reached =
      sourceTimeOfSlot(
        Duration.ZERO,
        Duration.ZERO,
        steadySpeedSteps(speed, Duration.INFINITE),
        slot,
        FrameRate.of(FIXTURE_FRAME_RATE),
        Duration.ZERO,
      )
    return frames[checkNotNull(nearestSourceFrame(frames, reached))]
  }

  private suspend fun movingSource(): MediaSource {
    val panned = Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, CLIP_LENGTH), effects = listOf(FIXTURE_PAN))
    return MediaSource.ofPath(export(Composition(listOf(Track(listOf(panned))))).path)
  }

  private fun composition(
    source: MediaSource,
    speed: Double,
  ): Composition =
    Composition(
      listOf(Track(listOf(Clip(source, TimeRange.of(Duration.ZERO, CLIP_LENGTH), speed = ClipSpeed.Constant(speed))))),
    )

  private fun reference(source: MediaSource): Composition =
    Composition(
      listOf(
        Track(
          listOf(Clip(source, TimeRange.of(Duration.ZERO, CLIP_LENGTH))),
          fadeIn = 1.seconds / FIXTURE_FRAME_RATE,
        ),
      ),
    )

  private companion object {
    const val REVISION = 300L
    const val MOVED_BELOW_PSNR_DB = 40.0

    val CASES = listOf(0.7 to 1.5.seconds, 1.5 to 800.milliseconds)
  }
}
