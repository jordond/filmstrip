package dev.jordond.filmstrip.player

import androidx.media3.common.Player
import androidx.media3.transformer.CompositionPlayer
import androidx.test.core.app.ActivityScenario
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.internal.engineFor
import dev.jordond.filmstrip.player.internal.surfaceApplications
import dev.jordond.filmstrip.player.internal.surfaceRedraws
import dev.jordond.filmstrip.player.internal.surfaceRepresents
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidPreviewSurfaceMediaTest {
  private val context = contractContext()

  @Test
  fun thePlatformPlayerRefusesEveryThreadButTheEnginesOwn() =
    runTest(timeout = TIMEOUT) {
      realTime {
        val player = Filmstrip(context) { playerBackend() }.preview(androidFixtureComposition())
        try {
          val native = player.nativePlayer.shouldBeInstanceOf<Player>()

          assertFailsWith<IllegalStateException> { native.isCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE) }
          assertFailsWith<IllegalStateException> { native.setVideoSurfaceView(null) }
        } finally {
          player.close()
        }
      }
    }

  @Test
  fun attachingTheSurfaceRendersAFirstFrameAndDetachingLeavesThePlayerReleasable() =
    runTest(timeout = TIMEOUT) {
      realTime {
        ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
          var host: SurfaceHostActivity? = null
          scenario.onActivity { activity -> host = activity }
          val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
          withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }

          val player = Filmstrip(context) { playerBackend() }.preview(androidFixtureComposition())
          val events = mutableListOf<PlaybackEvent>()
          val collector = launch { player.events.collect { events += it } }

          try {
            val handle = player.attachPreviewSurface(activity.surfaceView)
            player.awaitReady()
            player.play()
            awaitOrFail("a first frame to reach the surface") {
              events.count { it is PlaybackEvent.FirstFrameRendered } == 1
            }

            handle.cancel()
            handle.cancel()
          } finally {
            collector.cancel()
            player.close()
          }
        }
      }
    }

  @Test
  fun rebuildingTheGraphReportsAnotherFirstFrame() =
    runTest(timeout = TIMEOUT) {
      realTime {
        ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
          var host: SurfaceHostActivity? = null
          scenario.onActivity { activity -> host = activity }
          val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
          withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }

          val player = Filmstrip(context) { playerBackend() }.preview(androidFixtureComposition())
          val events = mutableListOf<PlaybackEvent>()
          val collector = launch { player.events.collect { events += it } }

          try {
            player.attachPreviewSurface(activity.surfaceView)
            player.awaitReady()
            player.play()
            awaitOrFail("the first composition to render") {
              events.count { it is PlaybackEvent.FirstFrameRendered } == 1
            }

            val trimmed =
              Composition(listOf(Track(listOf(Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, SHORTER))))))
            val reloaded =
              withTimeoutOrNull(BUDGET) { player.setComposition(trimmed, playWhenReady = true) }
                ?: fail("The rebuild never settled within $BUDGET.")
            reloaded.shouldBeInstanceOf<SetCompositionResult.Success>()

            awaitOrFail("the rebuilt composition to render") {
              events.count { it is PlaybackEvent.FirstFrameRendered } == 2
            }
          } finally {
            collector.cancel()
            player.close()
          }
        }
      }
    }

  @Test
  fun aSurfaceTakenUpAgainRendersAndSaysSo() =
    runTest(timeout = TIMEOUT) {
      realTime {
        ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
          var host: SurfaceHostActivity? = null
          scenario.onActivity { activity -> host = activity }
          val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
          withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }

          val player = Filmstrip(context) { playerBackend() }.preview(androidFixtureComposition())
          val events = mutableListOf<PlaybackEvent>()
          val collector = launch { player.events.collect { events += it } }

          try {
            val handle = player.attachPreviewSurface(activity.surfaceView)
            player.awaitReady()
            player.play()
            awaitOrFail("the first frame to reach the surface") {
              events.count { it is PlaybackEvent.FirstFrameRendered } == 1
            }

            player.pause()
            handle.cancel()

            player.attachPreviewSurface(activity.surfaceView)
            player.play()
            awaitOrFail("the surface taken up again to render") {
              events.count { it is PlaybackEvent.FirstFrameRendered } == 2
            }
          } finally {
            collector.cancel()
            player.close()
          }
        }
      }
    }

  @Test
  fun aBufferFixedBeforeAGraphIsUpIsHandedToThePlayerAgain() =
    runTest(timeout = TIMEOUT) {
      realTime {
        ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
          var host: SurfaceHostActivity? = null
          scenario.onActivity { activity -> host = activity }
          val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
          withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }
          activity.resizeSurface(WIDE.width, WIDE.height)
          awaitOrFail("the view to take its first shape") { activity.surfaceView.width == WIDE.width }

          val player = Filmstrip(context) { playerBackend() }.preview(androidFixtureComposition())
          val events = mutableListOf<PlaybackEvent>()
          val collector = launch { player.events.collect { events += it } }

          try {
            val engine = withClue("no engine") { engineFor(player.nativePlayer as CompositionPlayer).shouldNotBeNull() }
            player.attachPreviewSurface(activity.surfaceView)
            player.awaitReady()
            player.play()
            awaitOrFail("the first frame to reach the surface") {
              events.count { it is PlaybackEvent.FirstFrameRendered } == 1
            }

            awaitOrFail("the fixed buffer to reach the player") {
              engine.surfaceApplications >= APPLIED_BEFORE_A_GRAPH
            }
            delay(SETTLE)
            engine.surfaceApplications shouldBe APPLIED_BEFORE_A_GRAPH
          } finally {
            collector.cancel()
            player.close()
          }
        }
      }
    }

  @Test
  fun aViewResizedUnderAGraphLeavesTheBufferAlone() =
    runTest(timeout = TIMEOUT) {
      realTime {
        ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
          var host: SurfaceHostActivity? = null
          scenario.onActivity { activity -> host = activity }
          val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
          withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }
          activity.resizeSurface(WIDE.width, WIDE.height)
          awaitOrFail("the view to take its first shape") { activity.surfaceView.width == WIDE.width }

          val player = Filmstrip(context) { playerBackend() }.preview(androidFixtureComposition())
          val events = mutableListOf<PlaybackEvent>()
          val collector = launch { player.events.collect { events += it } }

          try {
            val engine = withClue("no engine") { engineFor(player.nativePlayer as CompositionPlayer).shouldNotBeNull() }
            player.attachPreviewSurface(activity.surfaceView)
            player.awaitReady()
            player.play()
            awaitOrFail("the first frame to reach the surface") {
              events.count { it is PlaybackEvent.FirstFrameRendered } == 1
            }
            player.pause()

            val rendered = player.previewInfo.value.outputSize
            awaitOrFail("the buffer to take the rendered frame") {
              activity.surfaceView.holder.surfaceFrame
                .width() == rendered.width
            }
            activity.surfaceView.holder.surfaceFrame
              .height() shouldBe rendered.height
            val applied = engine.surfaceApplications
            val redrawn = engine.surfaceRedraws

            activity.resizeSurface(TALL.width, TALL.height)
            awaitOrFail("the view to take its second shape") { activity.surfaceView.width == TALL.width }
            delay(SETTLE)

            activity.surfaceView.holder.surfaceFrame
              .width() shouldBe rendered.width
            activity.surfaceView.holder.surfaceFrame
              .height() shouldBe rendered.height
            engine.surfaceApplications shouldBe applied
            engine.surfaceRedraws shouldBe redrawn
          } finally {
            collector.cancel()
            player.close()
          }
        }
      }
    }

  @Test
  fun aSurfaceChangedUnderAPausedGraphIsSeekedBackRatherThanHandedOverAgain() =
    runTest(timeout = TIMEOUT) {
      realTime {
        ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
          var host: SurfaceHostActivity? = null
          scenario.onActivity { activity -> host = activity }
          val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
          withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }
          activity.resizeSurface(WIDE.width, WIDE.height)
          awaitOrFail("the view to take its first shape") { activity.surfaceView.width == WIDE.width }

          val player = Filmstrip(context) { playerBackend() }.preview(androidFixtureComposition())
          val events = mutableListOf<PlaybackEvent>()
          val collector = launch { player.events.collect { events += it } }

          try {
            val engine = withClue("no engine") { engineFor(player.nativePlayer as CompositionPlayer).shouldNotBeNull() }
            player.attachPreviewSurface(activity.surfaceView)
            player.awaitReady()
            player.play()
            awaitOrFail("the first frame to reach the surface") {
              events.count { it is PlaybackEvent.FirstFrameRendered } == 1
            }
            player.pause()

            val rendered = player.previewInfo.value.outputSize
            awaitOrFail("the buffer to take the rendered frame") {
              activity.surfaceView.holder.surfaceFrame
                .width() == rendered.width
            }
            delay(SETTLE)
            val applied = engine.surfaceApplications
            val represented = engine.surfaceRepresents

            activity.resizeBuffer(rendered.width / HALVED, rendered.height / HALVED)

            awaitOrFail("the resized surface to be drawn again") { engine.surfaceRepresents == represented + 1 }
            engine.surfaceApplications shouldBe applied
          } finally {
            collector.cancel()
            player.close()
          }
        }
      }
    }

  private suspend fun realTime(body: suspend () -> Unit) = withContext(Dispatchers.Default) { body() }

  private suspend fun VideoPlayer.awaitReady() =
    awaitOrFail("the preview to become ready, it sat on ${state.value.status}") {
      state.value.status == PlaybackStatus.Ready
    }

  private suspend fun awaitOrFail(
    description: String,
    condition: () -> Boolean,
  ) {
    val met =
      withTimeoutOrNull(BUDGET) {
        while (!condition()) delay(POLL)
        true
      }
    if (met != true) fail("Timed out after $BUDGET waiting for $description.")
  }

  private companion object {
    val TIMEOUT: Duration = 3.minutes
    val BUDGET: Duration = 30.seconds
    val POLL: Duration = 50.milliseconds

    val SHORTER: Duration = 900.milliseconds
    val SETTLE: Duration = 500.milliseconds

    const val APPLIED_BEFORE_A_GRAPH = 2
    const val HALVED = 2

    val WIDE = Size(960, 540)
    val TALL = Size(540, 960)
  }
}
