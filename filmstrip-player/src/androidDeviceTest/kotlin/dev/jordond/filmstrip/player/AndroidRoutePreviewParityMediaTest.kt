package dev.jordond.filmstrip.player

import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.core.app.ActivityScenario
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.route.FRAME_PROCESSOR_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.player.internal.ForcedPreviewRoute
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.displayShowsHdr
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesSimilar
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import androidx.media3.transformer.Composition as Media3Composition

@ExperimentalApi
class AndroidRoutePreviewParityMediaTest {
  @AfterTest
  fun unforce() {
    ForcedPreviewRoute.route = null
  }

  @Test
  fun thePreviewOnTheRouteShowsTheExportedFrameAtThreeSlotsAtThirtyOnThirty() =
    onRouteSurface(Case.Full) { rig ->
      rig.readyOnTheRoute()
      val last = rig.lastSlot()

      rig.seekAndShow(FIRST_SLOT)
      rig.seekAndShow(last / 2)
      rig.seekOffSlotAndShow(last - OFF_SLOT_MARGIN)
    }

  @Test
  fun thePreviewOnTheRouteShowsTheExportedFrameAtThreeSlotsAtTwentyFourOnThirty() =
    onRouteSurface(Case.Slower) { rig ->
      rig.readyOnTheRoute()
      val last = rig.lastSlot()
      val opening = rig.frames.count { it < 0 }

      rig.seekAndShow(opening + FIRST_SLOT)
      rig.seekAndShow((opening + last) / 2)
      rig.seekOffSlotAndShow(last - OFF_SLOT_MARGIN)
    }

  @Test
  fun aKeptHlgPreviewOnTheRouteShowsWhatTheSingleInputRouteShows() =
    runTest(timeout = TIMEOUT) {
      withContext(Dispatchers.Default) {
        assumeTrue(Build.VERSION.SDK_INT >= FRAME_PROCESSOR_MIN_SDK)
        assumeTrue(!runsOnEmulator && displayShowsHdr(contractContext()))
        val edit = hlgEdit()

        val single = shownAt(edit, PlayerConfig(), Media3Route.Single)
        val route = shownAt(edit, PlayerConfig(), Media3Route.TwoInput)

        route.forEachIndexed { index, (landed, frame) ->
          landed shouldBe single[index].first
          assertFramesSimilar(
            expected = single[index].second,
            actual = frame,
            minPsnrDb = MIN_PSNR_DB,
            minSsim = MIN_SSIM,
            message = "the kept HLG preview at $landed differs between the routes",
          )
        }
      }
    }

  @Test
  fun aToneMappedPreviewOnTheRouteShowsTheExportedFrame() =
    runTest(timeout = TIMEOUT) {
      withContext(Dispatchers.Default) {
        assumeTrue(Build.VERSION.SDK_INT >= FRAME_PROCESSOR_MIN_SDK)
        assumeTrue(!runsOnEmulator)
        val edit = hlgEdit()
        val config = PlayerConfig(exportSpec = ExportSpec(hdr = HdrMode.ToneMapToSdr))

        shownAt(edit, config, Media3Route.TwoInput, HLG_FRAME).forEach { (landed, frame) ->
          assertFramesSimilar(
            expected = androidToneMappedExportFrame(edit, landed),
            actual = frame,
            minPsnrDb = MIN_PSNR_DB,
            minSsim = MIN_SSIM,
            message = "the tone mapped preview at $landed is not the exported frame",
          )
        }
      }
    }

  @Test
  fun pausedSeeksAtTenEightyAndFourKStallNoneOnEitherRoute() =
    runTest(timeout = COST_TIMEOUT) {
      withContext(Dispatchers.Default) {
        assumeTrue(Build.VERSION.SDK_INT >= FRAME_PROCESSOR_MIN_SDK)
        assumeTrue(!runsOnEmulator)
        for (height in COST_HEIGHTS) {
          val edit = scaledEdit(height)
          for (route in Media3Route.entries) {
            val took = pausedSeekTimes(edit, route)
            Log.i(TAG, "cost ${height}p $route median ${took[took.size / 2]} p95 ${took[took.size * P95 / 100]}")
            took.size shouldBe COST_SEEKS
          }
        }
      }
    }

  private fun onRouteSurface(
    case: Case,
    body: suspend CoroutineScope.(HeldRig) -> Unit,
  ) = run {
    assumeTrue(Build.VERSION.SDK_INT >= FRAME_PROCESSOR_MIN_SDK)
    ForcedPreviewRoute.route = Media3Route.TwoInput
    onHeldSurface(case, body)
  }

  private suspend fun HeldRig.readyOnTheRoute() {
    ready()
    withClue("the preview is not on the route") { engine.previewRoute shouldBe Media3Route.TwoInput }
  }

  private suspend fun HeldRig.seekOffSlotAndShow(slot: Int) {
    val seeks = seeksCompleted
    player.seekTo(slotTime(slot) + OFF_SLOT, SeekAccuracy.Exact)
    awaitOrFail("the seek into slot $slot to land") { seeksCompleted > seeks }
    withClue("the seek into slot $slot reported another landing") {
      events.filterIsInstance<PlaybackEvent.SeekCompleted>().last().position shouldBe slotTime(slot)
    }
    settle(slot)
    shouldShow(slot)
  }

  private suspend fun shownAt(
    edit: Composition,
    config: PlayerConfig,
    route: Media3Route,
    read: Size = FIXTURE_FRAME,
  ): List<Pair<Duration, TestFrame>> {
    ForcedPreviewRoute.route = route
    return onPreview(edit, config) { player, events, view ->
      withClue("the preview is not on $route") {
        (player.engine() as Media3PlayerEngine).previewRoute shouldBe route
      }
      PROBES.map { at ->
        val seeks = events.count { it is PlaybackEvent.SeekCompleted }
        player.seekTo(at, SeekAccuracy.Exact)
        awaitOrFail("the seek to $at to land") { events.count { it is PlaybackEvent.SeekCompleted } > seeks }
        delay(SETTLE)
        events.filterIsInstance<PlaybackEvent.SeekCompleted>().last().position to view.copyPixels(read)
      }
    }
  }

  private suspend fun pausedSeekTimes(
    edit: Composition,
    route: Media3Route,
  ): List<Long> {
    ForcedPreviewRoute.route = route
    return onPreview(edit, PlayerConfig()) { player, events, _ ->
      val random = Random(COST_SEED)
      List(COST_SEEKS) {
        val at = random.nextLong(0, COST_SPAN.inWholeMilliseconds).milliseconds
        val seeks = events.count { it is PlaybackEvent.SeekCompleted }
        val started = SystemClock.elapsedRealtime()
        player.seekTo(at, SeekAccuracy.Exact)
        awaitOrFail("the seek to $at on $route to land", STALL) {
          events.count { it is PlaybackEvent.SeekCompleted } > seeks
        }
        SystemClock.elapsedRealtime() - started
      }.sorted()
    }
  }

  private suspend fun <T> onPreview(
    edit: Composition,
    config: PlayerConfig,
    body: suspend (VideoPlayer, List<PlaybackEvent>, SurfaceView) -> T,
  ): T =
    coroutineScope {
      var outcome: T? = null
      ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
        var host: SurfaceHostActivity? = null
        scenario.onActivity { host = it }
        val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
        withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }
        val player = contractFilmstrip { playerBackend() }.preview(edit, config)
        val events = CopyOnWriteArrayList<PlaybackEvent>()
        val collector = launch { player.events.collect { events += it } }
        try {
          player.attachPreviewSurface(activity.surfaceView)
          awaitOrFail("the preview to become ready") { player.state.value.status == PlaybackStatus.Ready }
          player.play()
          awaitOrFail("the composition to render") { events.any { it is PlaybackEvent.FirstFrameRendered } }
          player.pause()
          delay(SETTLE)
          outcome = body(player, events, activity.surfaceView)
        } finally {
          collector.cancel()
          player.close()
        }
      }
      withClue("the preview ran nothing") { outcome.shouldNotBeNull() }
    }

  private fun hlgEdit(): Composition =
    Composition(listOf(Track(listOf(Clip(androidFixture(HLG_CLIP), TimeRange.of(Duration.ZERO, HDR_LENGTH))))))

  private fun scaledEdit(height: Int): Composition =
    Composition(listOf(Track(listOf(Clip(scaledSource(height), TimeRange.of(Duration.ZERO, COST_LENGTH))))))

  private fun scaledSource(height: Int): MediaSource {
    val file = File(contractContext().cacheDir, "route-cost-$height.mp4")
    if (file.exists()) return MediaSource.ofPath(file.path)
    val source = androidFixture(LONG_CLIP_NAME) as MediaSource.Path
    val item =
      EditedMediaItem
        .Builder(MediaItem.fromUri(Uri.fromFile(File(source.path))))
        .setRemoveAudio(true)
        .setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(height))))
        .build()
    val part = File(file.path + ".part.mp4")
    val thread = HandlerThread("route-cost-export").apply { start() }
    val done = CountDownLatch(1)
    val failure = AtomicReference<String?>(null)
    Handler(thread.looper).post {
      Transformer
        .Builder(contractContext())
        .setVideoMimeType(MimeTypes.VIDEO_H264)
        .setLooper(thread.looper)
        .addListener(
          object : Transformer.Listener {
            override fun onCompleted(
              composition: Media3Composition,
              exportResult: ExportResult,
            ) {
              done.countDown()
            }

            override fun onError(
              composition: Media3Composition,
              exportResult: ExportResult,
              exportException: ExportException,
            ) {
              failure.set(exportException.toString())
              done.countDown()
            }
          },
        ).build()
        .start(
          Media3Composition
            .Builder(EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItem(item).build())
            .build(),
          part.path,
        )
    }
    done.await(SCALE_SECONDS, TimeUnit.SECONDS).shouldBeTrue()
    thread.quitSafely()
    failure.get() shouldBe null
    part.renameTo(file).shouldBeTrue()
    return MediaSource.ofPath(file.path)
  }

  private companion object {
    const val TAG = "RoutePreviewParity"
    const val OFF_SLOT_MARGIN = 6
    val OFF_SLOT: Duration = 10.milliseconds
    val PROBES: List<Duration> = listOf(200.milliseconds, 433.milliseconds, 610.milliseconds)
    const val HLG_CLIP = "android_export_hdr_hlg.mp4"
    val HLG_FRAME = Size(1280, 720)
    val HDR_LENGTH: Duration = 1.seconds
    const val LONG_CLIP_NAME = "apple_export_long.mp4"
    val COST_HEIGHTS = listOf(1080, 2160)
    val COST_LENGTH: Duration = 6.seconds
    val COST_SPAN: Duration = 5.seconds
    const val COST_SEEKS = 100
    const val COST_SEED = 7
    const val P95 = 95
    const val SCALE_SECONDS = 300L
    val STALL: Duration = 5.seconds
    val COST_TIMEOUT: Duration = 20.minutes
  }
}
