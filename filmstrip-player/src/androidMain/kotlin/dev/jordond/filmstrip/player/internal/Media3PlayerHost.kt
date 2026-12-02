package dev.jordond.filmstrip.player.internal

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.effect.MultipleInputVideoGraph
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.media3.internal.preview.ChosenTrackMediaSourceFactory
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.Volatile

@ExperimentalApi
internal class Media3PlayerHost(
  private val context: Context,
  private val scope: CoroutineScope,
  private val thread: HandlerThread,
  private val loads: Media3GraphLoads,
  private val status: Media3StatusTracker,
  private val seeks: Media3SeekCoordinator,
  private val loops: Media3LoopRangeController,
  private val surfaces: Media3SurfaceManager,
  private val onFrame: () -> Unit,
  private val onBuilt: (CompositionPlayer) -> Unit,
  private val onReleased: (CompositionPlayer) -> Unit,
  private val components: EngineComponents,
) {
  private val handler = Handler(thread.looper)

  val frameLog = Media3FrameLog(SystemClock::elapsedRealtimeNanos)

  @Volatile
  var player: CompositionPlayer? = null
    private set

  @Volatile
  private var epoch = 0

  private var takesMultipleInputs = false

  private var graphHdrMode: Int? = null

  fun <T> start(describe: (CompositionPlayer) -> T): T {
    var outcome: Result<T>? = null
    val done = CountDownLatch(1)
    handler.post {
      outcome =
        runCatching {
          val built = buildPlayer(multipleInputs = false)
          built.listenTo(epoch)
          player = built
          onBuilt(built)
          describe(built)
        }
      done.countDown()
    }
    done.await()
    return checkNotNull(outcome).getOrThrow()
  }

  fun playerFor(
    multipleInputs: Boolean,
    hdrMode: Int,
  ): CompositionPlayer {
    val standing = player
    val sameGraph = takesMultipleInputs == multipleInputs && (graphHdrMode ?: hdrMode) == hdrMode
    graphHdrMode = hdrMode
    if (standing != null && sameGraph && standing.playerError == null) return standing

    standing?.let {
      onReleased(it)
      it.release()
    }
    epoch++
    takesMultipleInputs = multipleInputs
    return buildPlayer(multipleInputs).also {
      it.listenTo(epoch)
      surfaces.attached?.applyTo(it)
      player = it
      onBuilt(it)
    }
  }

  fun release() {
    player?.let {
      onReleased(it)
      it.release()
    }
    player = null
    thread.quitSafely()
  }

  private fun buildPlayer(multipleInputs: Boolean): CompositionPlayer =
    previewPlayerBuilder(context, thread.looper)
      .apply { if (multipleInputs) setVideoGraphFactory(MultipleInputVideoGraph.Factory()) }
      .build()

  private fun CompositionPlayer.listenTo(generation: Int) {
    addListener(listenerFor(generation))
    addAnalyticsListener(
      object : AnalyticsListener {
        override fun onDroppedVideoFrames(
          eventTime: AnalyticsListener.EventTime,
          droppedFrames: Int,
          elapsedMs: Long,
        ) {
          if (generation == epoch) frameLog.dropped(droppedFrames)
        }
      },
    )
    setVideoFrameMetadataListener { presentationTimeUs, _, _, _ ->
      if (generation == epoch) {
        frameLog.handed(presentationTimeUs)
        status.renderedUs = presentationTimeUs
        seeks.frameDrawn()
        onFrame()
      }
    }
  }

  private fun listenerFor(generation: Int): Media3PlayerListener =
    Media3PlayerListener(
      generation = generation,
      standingGeneration = { epoch },
      player = { player },
      scope = scope,
      loads = loads,
      status = status,
      seeks = seeks,
      loops = loops,
      components = components,
    )
}

@ExperimentalApi
internal fun previewPlayerBuilder(
  context: Context,
  looper: Looper,
): CompositionPlayer.Builder =
  CompositionPlayer
    .Builder(context)
    .setLooper(looper)
    .setMediaSourceFactory(ChosenTrackMediaSourceFactory(context))
    .setAudioAttributes(MONITOR_AUDIO, true)
    .experimentalSetEnableReplayableCache(true)

private val MONITOR_AUDIO: AudioAttributes =
  AudioAttributes
    .Builder()
    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
    .setUsage(C.USAGE_MEDIA)
    .build()

internal fun displayShowsHdr(context: Context): Boolean {
  val display =
    context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
  return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
    display.mode.supportedHdrTypes.isNotEmpty()
  } else {
    @Suppress("DEPRECATION")
    display.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true
  }
}
