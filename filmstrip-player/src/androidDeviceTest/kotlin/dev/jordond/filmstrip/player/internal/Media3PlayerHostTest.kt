package dev.jordond.filmstrip.player.internal

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contractContext
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.time.Duration

class Media3PlayerHostTest {
  @Test
  fun startingBuildsThePlayerOnItsOwnThreadAndAnswersFromThere() =
    contractTest { scope ->
      val rig = Rig(scope)

      val described = rig.host.start { Looper.myLooper() }

      described shouldBe rig.thread.looper
      rig.built.single() shouldBeSameInstanceAs rig.host.player
      rig.onThread { rig.host.release() }
    }

  @Test
  fun aPlayerThatTakesTheInputsAskedForIsKept() =
    contractTest { scope ->
      val rig = Rig(scope)
      rig.host.start { }
      val standing = rig.host.player

      val kept =
        rig.onThread {
          rig.host.playerFor(
            false,
            Composition.HDR_MODE_KEEP_HDR,
            Media3Route.Single,
            RouteGrade.Sdr,
            FRAME,
            RATE,
          )
        }

      kept shouldBeSameInstanceAs standing
      rig.built.size shouldBe 1
      rig.released.size shouldBe 0
      rig.onThread { rig.host.release() }
    }

  @Test
  fun aPlayerThatCannotTakeTheInputsIsReleasedAndRebuilt() =
    contractTest { scope ->
      val rig = Rig(scope)
      rig.host.start { }
      val standing =
        rig.onThread {
          rig.host.playerFor(false, Composition.HDR_MODE_KEEP_HDR, Media3Route.TwoInput, RouteGrade.Sdr, FRAME, RATE)
        }

      val rebuilt =
        rig.onThread {
          rig.host.playerFor(true, Composition.HDR_MODE_KEEP_HDR, Media3Route.TwoInput, RouteGrade.Sdr, FRAME, RATE)
        }

      rig.released.last() shouldBeSameInstanceAs standing
      rig.built.last() shouldBeSameInstanceAs rebuilt
      rig.host.player shouldBeSameInstanceAs rebuilt
      rig.onThread {
        rig.host.playerFor(true, Composition.HDR_MODE_KEEP_HDR, Media3Route.TwoInput, RouteGrade.Sdr, FRAME, RATE)
      } shouldBeSameInstanceAs
        rebuilt
      rig.onThread { rig.host.release() }
    }

  @Test
  fun aPlayerAtAnotherHdrModeIsReleasedAndRebuiltAndAFreshOneTakesAnyMode() =
    contractTest { scope ->
      val rig = Rig(scope)
      rig.host.start { }
      val standing = rig.host.player

      val first =
        rig.onThread {
          rig.host.playerFor(
            false,
            Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL,
            Media3Route.Single,
            RouteGrade.Sdr,
            FRAME,
            RATE,
          )
        }
      first shouldBeSameInstanceAs standing

      val kept =
        rig.onThread {
          rig.host.playerFor(
            false,
            Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL,
            Media3Route.Single,
            RouteGrade.Sdr,
            FRAME,
            RATE,
          )
        }
      kept shouldBeSameInstanceAs standing

      val rebuilt =
        rig.onThread {
          rig.host.playerFor(false, Composition.HDR_MODE_KEEP_HDR, Media3Route.Single, RouteGrade.Sdr, FRAME, RATE)
        }
      rig.released.single() shouldBeSameInstanceAs standing
      rig.host.player shouldBeSameInstanceAs rebuilt
      rig.onThread { rig.host.release() }
    }

  @Test
  fun aPlayerOnAnotherRouteIsReleasedAndRebuilt() =
    contractTest { scope ->
      val rig = Rig(scope)
      rig.host.start { }
      val standing = rig.host.player

      val routed =
        rig.onThread {
          rig.host.playerFor(false, Composition.HDR_MODE_KEEP_HDR, Media3Route.TwoInput, RouteGrade.Sdr, FRAME, RATE)
        }

      rig.released.single() shouldBeSameInstanceAs standing
      rig.host.player shouldBeSameInstanceAs routed
      rig.host.route shouldBe Media3Route.TwoInput
      rig.onThread { rig.host.release() }
    }

  @Test
  fun aGradeChangeRebuildsTheRouteButNotTheSingleInputGraph() =
    contractTest { scope ->
      val rig = Rig(scope)
      rig.host.start { }
      val standing = rig.host.player
      val single =
        rig.onThread {
          rig.host.playerFor(false, Composition.HDR_MODE_KEEP_HDR, Media3Route.Single, RouteGrade.KeptHlg, FRAME, RATE)
        }
      single shouldBeSameInstanceAs standing

      val routed =
        rig.onThread {
          rig.host.playerFor(
            false,
            Composition.HDR_MODE_KEEP_HDR,
            Media3Route.TwoInput,
            RouteGrade.KeptHlg,
            FRAME,
            RATE,
          )
        }
      val regraded =
        rig.onThread {
          rig.host.playerFor(false, Composition.HDR_MODE_KEEP_HDR, Media3Route.TwoInput, RouteGrade.Sdr, FRAME, RATE)
        }

      rig.released shouldBe listOf(standing, routed)
      rig.host.player shouldBeSameInstanceAs regraded
      rig.onThread { rig.host.release() }
    }

  @Test
  fun anOutputSizeChangeRebuildsTheRouteButNotTheSingleInputGraph() =
    contractTest { scope ->
      val rig = Rig(scope)
      rig.host.start { }
      val standing = rig.host.player
      val single =
        rig.onThread {
          rig.host.playerFor(false, Composition.HDR_MODE_KEEP_HDR, Media3Route.Single, RouteGrade.Sdr, TURNED, RATE)
        }
      single shouldBeSameInstanceAs standing

      val routed =
        rig.onThread {
          rig.host.playerFor(false, Composition.HDR_MODE_KEEP_HDR, Media3Route.TwoInput, RouteGrade.Sdr, FRAME, RATE)
        }
      val kept =
        rig.onThread {
          rig.host.playerFor(false, Composition.HDR_MODE_KEEP_HDR, Media3Route.TwoInput, RouteGrade.Sdr, FRAME, RATE)
        }
      val turned =
        rig.onThread {
          rig.host.playerFor(false, Composition.HDR_MODE_KEEP_HDR, Media3Route.TwoInput, RouteGrade.Sdr, TURNED, RATE)
        }

      kept shouldBeSameInstanceAs routed
      rig.released shouldBe listOf(standing, routed)
      rig.host.player shouldBeSameInstanceAs turned
      rig.onThread { rig.host.release() }
    }

  @Test
  fun releasingLetsThePlayerGoAndStopsItsThread() =
    contractTest { scope ->
      val rig = Rig(scope)
      rig.host.start { }
      val standing = rig.host.player

      rig.onThread { rig.host.release() }

      rig.released.single() shouldBeSameInstanceAs standing
      rig.host.player shouldBe null
      awaitContract("the player's thread to stop") { !rig.thread.isAlive }
    }

  private class Rig(
    scope: CoroutineScope,
  ) {
    val thread = HandlerThread("filmstrip-host-test").apply { start() }
    private val handler = Handler(thread.looper)
    private val guard = WrapGuard()
    private val loads = Media3GraphLoads(scope)
    val built = mutableListOf<CompositionPlayer>()
    val released = mutableListOf<CompositionPlayer>()

    private val status =
      Media3StatusTracker(
        shutter = PreviewShutter(scope),
        hasPreview = { false },
        wrapsAtEnd = { false },
        position = { Duration.ZERO },
        duration = { Duration.ZERO },
        stopPlayer = { },
        setStatus = { },
        setStalled = { },
        setPlayWhenReady = { },
        reportExternalPlayWhenReady = { },
        emitEvent = { },
      )

    val host: Media3PlayerHost =
      Media3PlayerHost(
        context = contractContext(),
        scope = scope,
        thread = thread,
        loads = loads,
        status = status,
        seeks =
          Media3SeekCoordinator(
            scope = scope,
            handler = handler,
            player = { host.player },
            playback = { host.player?.playbackLooper?.let(::Handler) },
            resolved = { null },
            guard = guard,
            platformPositionMs = { 0L },
            loopWrap = { null },
            showsFrames = { false },
            scrubbing = { false },
            onIssued = { },
            onRedirected = { },
            onRepresented = { },
          ),
        loops =
          Media3LoopRangeController(
            loads = loads,
            handler = handler,
            player = { host.player },
            resolved = { null },
            guard = guard,
            playhead = { Duration.ZERO },
            recordPosition = { },
            seekTo = { },
            seekToWrap = { },
            pause = { },
            onLooped = { },
          ),
        surfaces =
          Media3SurfaceManager(
            scope = scope,
            handler = handler,
            player = { host.player?.let(::CompositionPlayerOutput) },
            rendered = { null },
            graphUp = { false },
            onDetached = { },
            drawnOnto = { false },
            represent = { },
          ),
        onFrame = { },
        onBuilt = { built += it },
        onReleased = { released += it },
        components = ComponentRegistry.Builder().build(),
      )

    fun <T> onThread(block: () -> T): T {
      var outcome: Result<T>? = null
      val done = CountDownLatch(1)
      handler.post {
        outcome = runCatching(block)
        done.countDown()
      }
      withClue("the player's thread never ran the block") { done.await(WAIT_SECONDS, TimeUnit.SECONDS).shouldBeTrue() }
      return checkNotNull(outcome).getOrThrow()
    }
  }

  private companion object {
    const val WAIT_SECONDS = 10L
    val FRAME = Size(1280, 720)

    val RATE = FrameRate.of(30)
    val TURNED = Size(720, 1280)
  }
}
