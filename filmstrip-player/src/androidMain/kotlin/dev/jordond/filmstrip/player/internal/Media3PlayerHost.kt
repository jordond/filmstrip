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
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.video.Frame
import androidx.media3.common.video.FrameProcessor
import androidx.media3.common.video.FrameWriter
import androidx.media3.common.video.HardwareBufferFrame
import androidx.media3.common.video.SyncFenceWrapper
import androidx.media3.effect.MultipleInputVideoGraph
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.preview.ChosenTrackMediaSourceFactory
import dev.jordond.filmstrip.media3.internal.preview.KeySeekReach
import dev.jordond.filmstrip.media3.internal.preview.SeekHold
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.decoderSampledProcessors
import dev.jordond.filmstrip.media3.internal.still.StillImageDecoderFactory
import dev.jordond.filmstrip.media3.internal.still.StillLimits
import dev.jordond.filmstrip.player.PlayerFeature
import dev.jordond.filmstrip.player.PlayerFeatures
import dev.jordond.filmstrip.transform.internal.stillLimitAdjustments
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.Volatile
import kotlin.math.abs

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
  private val onStream: (Int) -> Unit = {},
  private val onStillLimit: (List<Adjustment>) -> Unit = {},
  private val tunePlayer: CompositionPlayer.Builder.() -> Unit = {},
) {
  private val handler = Handler(thread.looper)

  private val stillLimits =
    StillLimits { limit -> handler.post { onStillLimit(listOf(limit).stillLimitAdjustments()) } }

  val frameLog = Media3FrameLog(SystemClock::elapsedRealtimeNanos)

  @Volatile
  var player: CompositionPlayer? = null
    private set

  @Volatile
  private var epoch = 0

  private var takesMultipleInputs = false

  private var graphHdrMode: Int? = null

  private var graphGrade: RouteGrade? = null

  private var graphSize: Size? = null

  @Volatile
  var route: Media3Route = Media3Route.Single
    private set

  @Volatile
  var seekGate: RouteSeekGate? = null
    private set

  @Volatile
  private var playing = false

  @Volatile
  private var standingListener: Media3PlayerListener? = null

  val frameRateVote =
    RouteFrameRateVote(
      { surfaces.previewTarget?.routeHolder()?.surface },
      { route == Media3Route.TwoInput },
      ::voteSurfaceFrameRate,
    )

  fun <T> start(describe: (CompositionPlayer) -> T): T {
    var outcome: Result<T>? = null
    val done = CountDownLatch(1)
    handler.post {
      outcome =
        runCatching {
          val built = buildPlayer(multipleInputs = false, route = route, grade = RouteGrade.Sdr, generation = epoch)
          built.listenTo(epoch, route)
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
    route: Media3Route,
    grade: RouteGrade,
    size: Size,
    frameRate: FrameRate,
  ): CompositionPlayer {
    val standing = player
    val sameGraph =
      takesMultipleInputs == multipleInputs &&
        (graphHdrMode ?: hdrMode) == hdrMode &&
        this.route == route &&
        (route == Media3Route.Single || (graphGrade == grade && graphSize == size))
    graphHdrMode = hdrMode
    graphGrade = grade
    graphSize = size
    this.route = route
    frameRateVote.load(frameRate)
    if (standing != null && sameGraph && standing.playerError == null) {
      seekGate?.reset()
      return standing
    }

    standing?.let {
      onReleased(it)
      it.release()
    }
    epoch++
    playing = false
    takesMultipleInputs = multipleInputs
    return buildPlayer(multipleInputs, route, grade, epoch).also {
      it.listenTo(epoch, route)
      surfaces.attached?.applyTo(CompositionPlayerOutput(it))
      player = it
      frameRateVote.playing(false)
      frameRateVote.renew()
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

  private fun buildPlayer(
    multipleInputs: Boolean,
    route: Media3Route,
    grade: RouteGrade,
    generation: Int,
  ): CompositionPlayer {
    stillLimits.reset()
    val playback = AtomicReference<Handler?>(null)
    val hold = SeekHold()
    val onPlayback: (Runnable) -> Unit = { checkNotNull(playback.get()).post(it) }
    val gate =
      RouteSeekGate(hold, onPlayback, behindMedia3Release(onPlayback) { handler.post(it) })
        .takeIf { route == Media3Route.TwoInput }
    seekGate = gate
    val onScreen = { presentationTimeUs: Long, displayTimeNs: Long, releaseTimeNs: Long ->
      val now = System.nanoTime()
      val wait = waitForDisplayMs(displayTimeNs, now)
      val shownAt = SystemClock.elapsedRealtimeNanos() + displayTimeNs.coerceAtLeast(now) - now
      val stream = gate?.streamOf(releaseTimeNs)
      playback.get()?.postDelayed({ shown(generation, presentationTimeUs, shownAt, gate?.wants(stream) ?: true) }, wait)
      Unit
    }
    val drawsToSurface = {
      surfaces.previewTarget
        ?.routeHolder()
        ?.surface
        ?.isValid == true
    }
    return previewPlayerBuilder(context, thread.looper, seeks.keyReach, stillLimits, hold)
      .apply(tunePlayer)
      .apply {
        when (route) {
          Media3Route.Single -> {
            if (multipleInputs) setVideoGraphFactory(MultipleInputVideoGraph.Factory())
          }
          Media3Route.TwoInput -> {
            setFrameProcessorFactory(
              previewProcessors(context, grade, onScreen, gate, drawsToSurface, onStream) { playing },
            )
          }
        }
      }.build()
      .also { playback.set(Handler(it.playbackLooper)) }
  }

  private fun shown(
    generation: Int,
    presentationTimeUs: Long,
    shownAtNanos: Long = frameLog.now(),
    ofSeek: Boolean = true,
  ) {
    if (generation != epoch) return
    frameLog.handed(presentationTimeUs, shownAtNanos)
    status.renderedUs = presentationTimeUs
    if (route == Media3Route.TwoInput && !status.surfaceRendered) standingListener?.onRenderedFirstFrame()
    if (ofSeek) seeks.frameDrawn()
    onFrame()
  }

  private fun CompositionPlayer.listenTo(
    generation: Int,
    route: Media3Route,
  ) {
    addListener(listenerFor(generation).also { standingListener = it })
    addListener(
      object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
          if (generation != epoch) return
          playing = isPlaying
          frameRateVote.playing(isPlaying)
        }
      },
    )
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
    if (route == Media3Route.Single) {
      setVideoFrameMetadataListener { presentationTimeUs, _, _, _ -> shown(generation, presentationTimeUs) }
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
  reach: KeySeekReach,
  stillLimits: StillLimits = StillLimits(),
  hold: SeekHold = SeekHold(),
): CompositionPlayer.Builder =
  CompositionPlayer
    .Builder(context)
    .setLooper(looper)
    .setMediaSourceFactory(ChosenTrackMediaSourceFactory(context, reach, hold))
    .setImageDecoderFactory(StillImageDecoderFactory(stillLimits))
    .setAudioAttributes(MONITOR_AUDIO, true)
    .experimentalSetEnableReplayableCache(true)

internal fun previewFeaturesOf(
  built: CompositionPlayer,
  context: Context,
): PlayerFeatures =
  PlayerFeatures(
    buildSet {
      add(PlayerFeature.FrameReadback)
      add(PlayerFeature.FrameStepping)
      add(PlayerFeature.LiveParameterRedraw)
      add(PlayerFeature.Shuttle)
      if (built.isCommandAvailable(Player.COMMAND_SET_VOLUME)) add(PlayerFeature.AudioMonitoring)
      if (displayShowsHdr(context)) add(PlayerFeature.HdrPreview)
    },
  )

@ExperimentalApi
internal fun previewProcessors(
  context: Context,
  grade: RouteGrade,
  onScreen: (presentationTimeUs: Long, displayTimeNs: Long, releaseTimeNs: Long) -> Unit = { _, _, _ -> },
  gate: RouteSeekGate? = null,
  drawsToSurface: () -> Boolean = { true },
  onStream: (Int) -> Unit = {},
  playing: () -> Boolean = { true },
): FrameProcessor.Factory =
  ScreenProcessors(decoderSampledProcessors(context, grade), onScreen, gate, drawsToSurface, onStream, playing)

@ExperimentalApi
internal fun screenFormatOf(format: Format): Format =
  if (ColorInfo.isWideColorGamut(format.colorInfo)) {
    format
  } else {
    format.buildUpon().setColorInfo(ColorInfo.SRGB_BT709_FULL).build()
  }

@ExperimentalApi
private class ScreenProcessors(
  private val processors: FrameProcessor.Factory,
  private val onScreen: (Long, Long, Long) -> Unit,
  private val gate: RouteSeekGate?,
  private val drawsToSurface: () -> Boolean,
  private val onStream: (Int) -> Unit,
  private val playing: () -> Boolean,
) : FrameProcessor.Factory {
  override fun create(
    output: FrameWriter,
    listenerExecutor: Executor,
    listener: FrameProcessor.Listener,
  ): FrameProcessor {
    val processor = processors.create(ScreenWriter(output, onScreen, playing), listenerExecutor, listener)
    return gate?.let {
      GatedFrameProcessor(
        processor,
        it,
        listenerExecutor,
        listener,
        output,
        drawsToSurface,
        onStream,
      )
    }
      ?: processor
  }
}

@ExperimentalApi
private class ScreenWriter(
  private val writer: FrameWriter,
  private val onScreen: (Long, Long, Long) -> Unit,
  playing: () -> Boolean,
) : FrameWriter by writer {
  private val times = RepeatDisplayTimes(playing)

  override fun configure(
    format: Format,
    usage: Long,
  ) {
    writer.configure(screenFormatOf(format), usage)
  }

  override fun queueInputFrame(
    frame: Frame,
    writeCompleteFence: SyncFenceWrapper?,
  ) {
    val handed = frame.displayTimeNs
    val displayTimeNs = times.displayTimeOf(frame.contentTimeUs, handed, System.nanoTime())
    val shown =
      if (displayTimeNs == handed || frame !is HardwareBufferFrame) {
        frame
      } else {
        frame.buildUpon().setMetadata(frame.metadata + (Frame.KEY_DISPLAY_TIME_NS to displayTimeNs)).build()
      }
    writer.queueInputFrame(shown, writeCompleteFence)
    onScreen(frame.contentTimeUs, displayTimeNs, handed)
  }
}

internal class RepeatDisplayTimes(
  private val playing: () -> Boolean = { true },
) {
  private var parentDisplayNs = C.TIME_UNSET

  private var parentShownNs = C.TIME_UNSET

  private var parentContentUs = 0L

  private var lastContentUs = Long.MIN_VALUE

  private var lastShownNs = C.TIME_UNSET

  private var lastPlayed = false

  fun displayTimeOf(
    contentTimeUs: Long,
    displayTimeNs: Long,
    nowNs: Long,
  ): Long {
    val advanced = contentTimeUs > lastContentUs
    val played = playing()
    val repeat = displayTimeNs != C.TIME_UNSET && displayTimeNs == parentDisplayNs && advanced
    val shownNs =
      if (repeat) {
        repeatDisplayTimeNs(parentShownNs, parentContentUs, contentTimeUs)
      } else {
        val onCadenceNs =
          if (advanced && played && lastPlayed) {
            cadenceDisplayTimeNs(
              lastShownNs,
              lastContentUs,
              contentTimeUs,
              displayTimeNs,
            )
          } else {
            displayTimeNs
          }
        parentDisplayNs = displayTimeNs
        parentShownNs = if (onCadenceNs == C.TIME_UNSET) onCadenceNs else maxOf(onCadenceNs, nowNs)
        parentContentUs = contentTimeUs
        onCadenceNs
      }
    lastContentUs = contentTimeUs
    lastShownNs = shownNs
    lastPlayed = played
    return shownNs
  }
}

internal fun cadenceDisplayTimeNs(
  lastShownNs: Long,
  lastContentUs: Long,
  contentTimeUs: Long,
  displayTimeNs: Long,
): Long {
  if (displayTimeNs == C.TIME_UNSET || lastShownNs == C.TIME_UNSET) return displayTimeNs
  val slotNs = (contentTimeUs - lastContentUs) * NANOS_PER_MICRO
  val expectedNs = lastShownNs + slotNs
  if (abs(displayTimeNs - expectedNs) >= slotNs + MEDIA3_MAX_RELEASE_ADJUSTMENT_NS) return displayTimeNs
  val stepNs = slotNs / MEDIA3_RELEASE_STEP_SLOT_DIVISOR
  return displayTimeNs.coerceIn(expectedNs - stepNs, expectedNs + stepNs)
}

internal fun repeatDisplayTimeNs(
  parentDisplayNs: Long,
  parentContentUs: Long,
  contentTimeUs: Long,
): Long = parentDisplayNs + (contentTimeUs - parentContentUs) * NANOS_PER_MICRO

internal fun waitForDisplayMs(
  displayTimeNs: Long,
  nowNs: Long,
): Long {
  if (displayTimeNs == C.TIME_UNSET || displayTimeNs <= nowNs) return 0
  return (displayTimeNs - nowNs + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI
}

private const val NANOS_PER_MICRO = 1_000L

private const val MEDIA3_RELEASE_STEP_SLOT_DIVISOR = 3L

private const val MEDIA3_MAX_RELEASE_ADJUSTMENT_NS = 20_000_000L

private const val NANOS_PER_MILLI = 1_000_000L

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
