package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerEngineId
import dev.jordond.filmstrip.player.PlayerState
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.ReadbackResult
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.frameAt
import dev.jordond.filmstrip.player.readbackPositions
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class EngineVideoPlayerTest {
  @Test
  fun `an engine id prints as its value`() {
    PlayerEngineId("filmstrip.test").toString() shouldBe "filmstrip.test"
  }

  @Test
  fun theInitialCompositionIsLoadedHoldingThePlayheadAndPaused() {
    val engine = FakePlayerEngine()

    EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())

    val request = engine.requests.single()
    request.composition shouldBeSameInstanceAs FIRST
    request.startAt.shouldBeNull()
    request.playWhenReady shouldBe false
  }

  @Test
  fun whatTheEnginePushesReachesStateAndPreviewInfo() {
    val engine = FakePlayerEngine()
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
    val ready = PlayerState(PlaybackStatus.Ready, true, false, false, 4.seconds, shuttleRate = null)
    val info =
      PreviewInfo(Size(1280, 720), 0.5f, EffectParity.Exact, emptyList(), emptyList(), inertNotices = emptyList())

    player.state.value shouldBe PlayerState.Initial

    engine.push { onStateChanged(ready) }
    engine.push { onPreviewInfo(info) }

    player.state.value shouldBeSameInstanceAs ready
    player.previewInfo.value shouldBeSameInstanceAs info
  }

  @Test
  fun anEngineEventReachesACollectorOnce() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
      val heard = mutableListOf<PlaybackEvent>()
      backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { player.events.collect { heard += it } }

      engine.push { onEvent(PlaybackEvent.FirstFrameRendered) }

      heard shouldBe listOf<PlaybackEvent>(PlaybackEvent.FirstFrameRendered)
    }

  @Test
  fun aSurfaceReadsTheStandingPlayheadAgainWhenTheFrameUnderItIsRedrawn() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
      val reads = mutableListOf<Duration>()
      backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        player.readbackPositions(33.milliseconds).collect { reads += it }
      }
      engine.push {
        onStateChanged(
          PlayerState(PlaybackStatus.Ready, false, false, false, 4.seconds, shuttleRate = null),
        )
      }
      reads shouldBe listOf(Duration.ZERO)

      engine.push { onFrameRedrawn() }

      reads shouldBe listOf(Duration.ZERO, Duration.ZERO)
    }

  @Test
  fun aSurfaceReadsTheStandingPlayheadAgainWhenAReloadConflatesItsStatusMoves() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
      val reads = mutableListOf<Duration>()
      backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        player.readbackPositions(33.milliseconds).collect { reads += it }
      }
      engine.push {
        onStateChanged(
          PlayerState(PlaybackStatus.Ready, false, false, false, 4.seconds, shuttleRate = null),
        )
      }
      reads shouldBe listOf(Duration.ZERO)

      engine.push { onEvent(PlaybackEvent.FirstFrameRendered) }

      reads shouldBe listOf(Duration.ZERO, Duration.ZERO)
    }

  @Test
  fun aSurfaceReadsNothingWhileNoCompositionIsPresentable() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
      val reads = mutableListOf<Duration>()
      backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        player.readbackPositions(33.milliseconds).collect { reads += it }
      }

      engine.push { onFrameRedrawn() }

      reads shouldBe emptyList()
    }

  @Test
  fun aSeekMovesThePositionBeforeTheEngineReportsIt() {
    val engine = FakePlayerEngine()
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())

    player.seekTo(3.seconds, SeekAccuracy.Nearest)

    player.currentPosition() shouldBe 3.seconds
    engine.seeks shouldBe listOf(3.seconds to SeekAccuracy.Nearest)

    engine.push { onPosition(2_900.milliseconds) }

    player.currentPosition() shouldBe 2_900.milliseconds
  }

  @Test
  fun aTickedPositionFlowWakesOnlyWhenTheSnappedValueChanges() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
      val seen = mutableListOf<Duration>()
      backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        player.positionFlow(100.milliseconds).toList(seen)
      }

      for (millis in listOf(40, 90, 120, 199, 260)) engine.push { onPosition(millis.milliseconds) }

      seen shouldBe listOf(Duration.ZERO, 100.milliseconds, 200.milliseconds)
    }

  @Test
  fun anUntickedPositionFlowCarriesEveryPositionUnsnapped() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
      val seen = mutableListOf<Duration>()
      backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        player.positionFlow(Duration.ZERO).toList(seen)
      }

      for (millis in listOf(40, 90, 120)) engine.push { onPosition(millis.milliseconds) }

      seen shouldBe listOf(Duration.ZERO, 40.milliseconds, 90.milliseconds, 120.milliseconds)
    }

  @Test
  fun aPositionListenerHearsEachSnappedValueOnceUntilItIsCancelled() {
    val engine = FakePlayerEngine()
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
    val heard = mutableListOf<Duration>()

    val handle = player.addPositionListener(250.milliseconds) { heard += it }
    for (millis in listOf(10, 240, 260, 499, 760)) engine.push { onPosition(millis.milliseconds) }
    engine.push { onStateChanged(PlayerState.Initial) }
    handle.cancel()
    engine.push { onPosition(2.seconds) }

    heard shouldBe listOf(Duration.ZERO, 250.milliseconds, 750.milliseconds)
  }

  @Test
  fun aPositionListenerHearsASeekBeforeTheEngineLandsOnIt() {
    val engine = FakePlayerEngine()
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
    val heard = mutableListOf<Duration>()

    player.addPositionListener(Duration.ZERO) { heard += it }
    player.seekTo(1_500.milliseconds, SeekAccuracy.Exact)

    heard shouldBe listOf(Duration.ZERO, 1_500.milliseconds)
    heard.last() shouldBe player.currentPosition()
  }

  @Test
  fun aStateListenerHearsStatesAndNothingElse() {
    val engine = FakePlayerEngine()
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
    val heard = mutableListOf<PlayerState>()
    val ready = PlayerState(PlaybackStatus.Ready, false, false, false, 4.seconds, shuttleRate = null)

    player.addStateListener { heard += it }
    engine.push { onPosition(1.seconds) }
    engine.push { onEvent(PlaybackEvent.FirstFrameRendered) }
    engine.push { onStateChanged(ready) }

    heard shouldBe listOf(PlayerState.Initial, ready)
  }

  @Test
  fun settingACompositionSuspendsUntilTheEngineAnswers() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())

      val result = async { player.setComposition(SECOND, startAt = 1.seconds, playWhenReady = true) }
      runCurrent()
      val request = engine.requests.last()
      request.composition shouldBeSameInstanceAs SECOND
      request.startAt shouldBe 1.seconds
      request.playWhenReady shouldBe true
      result.isActive.shouldBeTrue()

      engine.answerLast(SetCompositionResult.Success(4.seconds))

      result.await() shouldBe SetCompositionResult.Success(4.seconds)
    }

  @Test
  fun cancellingASuspendedLoadCancelsTheEngineRequest() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())

      val result = async { player.setComposition(SECOND, startAt = null, playWhenReady = false) }
      runCurrent()
      result.cancel()
      runCurrent()

      engine.cancelledRequests shouldBe 1
    }

  @Test
  fun closingDetachesFromTheEngineAndDisposesIt() {
    val engine = FakePlayerEngine()
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())

    player.close()

    engine.listeners.size shouldBe 0
    engine.disposed.shouldBeTrue()
  }

  @Test
  fun theStateReadsReleasedAsSoonAsCloseReturns() {
    val engine = FakePlayerEngine()
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
    engine.push { onStateChanged(PlayerState(PlaybackStatus.Ready, true, false, false, 4.seconds, null)) }

    player.close()

    player.state.value.status shouldBe PlaybackStatus.Released
    player.state.value.duration shouldBe 4.seconds
  }

  @Test
  fun aStateListenerIsToldReleasedOnce() {
    val engine = FakePlayerEngine()
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
    val heard = mutableListOf<PlaybackStatus>()
    player.addStateListener { heard += it.status }

    player.close()
    player.close()

    heard.count { it == PlaybackStatus.Released } shouldBe 1
    engine.push { onStateChanged(PlayerState(PlaybackStatus.Released, false, false, false, null, null)) }
    heard.count { it == PlaybackStatus.Released } shouldBe 1
  }

  @Test
  fun aClosedPlayerAnswersEveryLoadSupersededWithoutTheEngine() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
      var answered: SetCompositionResult? = null
      player.close()

      withTimeout(1.seconds) { player.setComposition(SECOND, startAt = null, playWhenReady = true) } shouldBe
        SetCompositionResult.Superseded
      player.setComposition(SetCompositionRequest(FIRST)) { answered = it }

      answered shouldBe SetCompositionResult.Superseded
      engine.requests.size shouldBe 1
    }

  @Test
  fun aClosedPlayerAnswersAFrameReadReleasedWithoutTheEngine() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
      player.close()

      val result = withTimeout(1.seconds) { player.readback.frameAt(Duration.ZERO) }

      result.shouldBeInstanceOf<ReadbackResult.Failure>().error.shouldBeInstanceOf<PlaybackError.Released>()
      engine.readbacks shouldBe 0
    }

  @Test
  fun aClosedPlayerIgnoresTransportAndEmitsNothing() =
    runTest {
      val engine = FakePlayerEngine()
      val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
      val heard = mutableListOf<PlaybackEvent>()
      backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { player.events.collect { heard += it } }
      player.close()

      player.play()
      player.seekTo(2.seconds, SeekAccuracy.Exact)
      player.close()
      engine.push { onEvent(PlaybackEvent.FirstFrameRendered) }

      engine.calls.shouldBeEmpty()
      engine.seeks.shouldBeEmpty()
      player.currentPosition() shouldBe Duration.ZERO
      heard.shouldBeEmpty()
    }

  @Test
  fun transportAndRangeCallsReachTheEngine() {
    val engine = FakePlayerEngine()
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
    val range = TimeRange.of(1.seconds, 3.seconds)

    player.play()
    player.pause()
    player.stepFrames(-2)
    player.setVolume(0.25f)
    player.setLoopRange(range)
    player.setPlaybackRange(null)
    player.setQualityPolicy(PreviewQualityPolicy.Full)
    player.setExportSpec(ExportSpec(hdr = HdrMode.ToneMapToSdr))

    engine.calls shouldBe
      listOf(
        "play",
        "pause",
        "step -2",
        "volume 0.25",
        "loop $range",
        "range null",
        "quality Full",
        "export ToneMapToSdr",
      )
  }

  private companion object {
    val FIRST: Composition = compositionOf { clip(MediaSource.ofPath("/fixtures/first.mp4")) }

    val SECOND: Composition = compositionOf { clip(MediaSource.ofPath("/fixtures/second.mp4")) }
  }
}
