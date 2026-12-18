package dev.jordond.filmstrip.player.internal.thumbnail

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.inspector.frame.FrameExtractor
import com.google.common.util.concurrent.ListenableFuture
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.preview.Media3Readback
import dev.jordond.filmstrip.media3.internal.preview.Media3ReadbackPlan
import dev.jordond.filmstrip.media3.internal.preview.mixedInReadbackSourceFactory
import dev.jordond.filmstrip.media3.internal.preview.readbackSourceFactory
import dev.jordond.filmstrip.media3.internal.still.StillLimits
import dev.jordond.filmstrip.player.internal.Media3StillFrames
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.extractorPositionsMs
import dev.jordond.filmstrip.thumbnail.ThumbnailBatchCallback
import dev.jordond.filmstrip.thumbnail.ThumbnailCallback
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration

internal class Media3ThumbnailSource(
  private val scope: CoroutineScope,
  private val context: Context,
  private val planner: Media3ThumbnailPlanner,
) : ThumbnailSource {
  private val stills = Media3StillFrames(context, StillLimits())

  override fun requestThumbnail(
    request: ThumbnailRequest,
    callback: ThumbnailCallback,
  ): Cancellable = requestThumbnails(listOf(request)) { _, result -> callback.onThumbnail(result) }

  override fun requestThumbnails(
    requests: List<ThumbnailRequest>,
    callback: ThumbnailBatchCallback,
  ): Cancellable {
    if (requests.isEmpty()) return Cancellable { }

    val run = Media3ThumbnailRun(callback)
    val job = scope.launch { serve(requests, run) }

    return Cancellable {
      job.cancel()
      run.cancel()
    }
  }

  private suspend fun serve(
    requests: List<ThumbnailRequest>,
    run: Media3ThumbnailRun,
  ) {
    val thread = HandlerThread(THREAD_NAME).also { it.start() }
    if (!run.attach(thread)) return
    val reader = Handler(thread.looper).asCoroutineDispatcher(THREAD_NAME)

    try {
      var from = 0
      while (from < requests.size && !run.isCancelled) {
        currentCoroutineContext().ensureActive()
        val head = requests[from]
        var to = from + 1

        while (to < requests.size && requests[to].lowersWith(head)) {
          currentCoroutineContext().ensureActive()
          to++
        }

        serveLowering(reader, requests.subList(from, to), from, run)
        from = to
      }
    } finally {
      run.release()
    }
  }

  private suspend fun serveLowering(
    reader: CoroutineDispatcher,
    group: List<ThumbnailRequest>,
    offset: Int,
    run: Media3ThumbnailRun,
  ) {
    planner.lowered(group.first()) { plan ->
      when (plan) {
        is PlanResult.Refused -> run.failAll(group, offset, plan.error)
        is PlanResult.Ready -> serveReadbacks(reader, plan.plan, group, offset, run)
      }
    }
  }

  private suspend fun serveReadbacks(
    reader: CoroutineDispatcher,
    plan: Media3ReadbackPlan,
    group: List<ThumbnailRequest>,
    offset: Int,
    run: Media3ThumbnailRun,
  ) {
    val readbacks =
      try {
        planner.readbacksAt(plan, group.map { it.position }, group.first().effectsRevision)
      } catch (refused: Media3LoweringFailure) {
        return run.failAll(group, offset, refused.error)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (
        @Suppress("TooGenericExceptionCaught") broken: Exception,
      ) {
        return run.failAll(group, offset, broken.asFailure())
      } ?: return run.failAll(group, offset, FilmstripError.Underlying(null, NO_CLIP))

    var from = 0
    while (from < group.size && !run.isCancelled) {
      currentCoroutineContext().ensureActive()
      val readback = readbacks[from]
      if (readback.mixedIn.isNotEmpty()) {
        serveMixed(reader, readback, group[from], offset + from, run)
        from++
        continue
      }
      val still = readback.span.still
      val precise = group[from].precise
      var to = from + 1
      while (to < group.size && readbacks[to] === readback && (still || group[to].precise == precise)) {
        currentCoroutineContext().ensureActive()
        to++
      }

      val stretch = group.subList(from, to)
      if (still) {
        serveStill(readback, stretch, offset + from, run)
      } else {
        serveClip(reader, readback, precise, stretch, offset + from, run)
      }
      from = to
    }
  }

  private suspend fun serveMixed(
    reader: CoroutineDispatcher,
    readback: Media3Readback,
    request: ThumbnailRequest,
    offset: Int,
    run: Media3ThumbnailRun,
  ) {
    val one = listOf(request)
    try {
      readback.mixedIn.forEachIndexed { index, picture -> drawMixedIn(reader, picture, index, request) }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (
      @Suppress("TooGenericExceptionCaught") broken: Exception,
    ) {
      return run.failAll(one, offset, broken.asFailure())
    }
    if (readback.span.still) {
      serveStill(readback, one, offset, run)
    } else {
      serveClip(reader, readback, request.precise, one, offset, run)
    }
  }

  private suspend fun drawMixedIn(
    reader: CoroutineDispatcher,
    mixed: Media3Readback,
    index: Int,
    request: ThumbnailRequest,
  ) {
    if (mixed.span.still) {
      val picture = stills.picture(mixed)
      try {
        stills.drawAt(picture, mixed, request.position).recycle()
      } finally {
        picture.recycle()
      }
      return
    }
    val extractor =
      withContext(reader) { extractorOf(mixed, request.precise, mixedInReadbackSourceFactory(context, index)) }
    try {
      withContext(reader) { extractor.drawn(mixed, request.position, request.precise) }
    } finally {
      withContext(NonCancellable + reader) { extractor.close() }
    }
  }

  private fun extractorOf(
    readback: Media3Readback,
    precise: Boolean,
    factory: MediaSource.Factory = readbackSourceFactory(context),
  ): FrameExtractor =
    FrameExtractor
      .Builder(context, readback.span.item)
      .setMediaSourceFactory(factory)
      .setEffects(readback.effects)
      .setSeekParameters(if (precise) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC)
      .build()

  private suspend fun serveStill(
    readback: Media3Readback,
    group: List<ThumbnailRequest>,
    offset: Int,
    run: Media3ThumbnailRun,
  ) {
    val picture =
      try {
        stills.picture(readback)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (
        @Suppress("TooGenericExceptionCaught") broken: Exception,
      ) {
        return run.failAll(group, offset, broken.asFailure())
      }

    try {
      group.forEachIndexed { at, request ->
        if (run.isCancelled) return
        val drawn =
          try {
            stills.drawAt(picture, readback, request.position)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (
            @Suppress("TooGenericExceptionCaught") broken: Exception,
          ) {
            return run.failAll(group.subList(at, group.size), offset + at, broken.asFailure())
          }
        run.deliver(
          offset + at,
          FrameResult.Success(image = PlatformImage(drawn), presentationTime = request.position),
        )
      }
    } finally {
      picture.recycle()
    }
  }

  private fun Exception.asFailure(): FilmstripError = FilmstripError.Underlying(null, failureDetail())

  private suspend fun serveClip(
    reader: CoroutineDispatcher,
    readback: Media3Readback,
    precise: Boolean,
    group: List<ThumbnailRequest>,
    offset: Int,
    run: Media3ThumbnailRun,
  ) {
    var built: FrameExtractor? = null
    val extractor =
      try {
        withContext(reader) { extractorOf(readback, precise).also { built = it } }
      } catch (cancelled: CancellationException) {
        built?.let { run.close(it, reader) }
        throw cancelled
      }
    if (!run.accepts(extractor, reader)) return

    try {
      group.forEachIndexed { at, request ->
        if (run.isCancelled) return
        run.deliver(offset + at, extractor.decode(reader, readback, request.position, precise))
      }
    } finally {
      run.close(extractor, reader)
    }
  }

  private suspend fun FrameExtractor.decode(
    reader: CoroutineDispatcher,
    readback: Media3Readback,
    position: Duration,
    precise: Boolean,
  ): FrameResult {
    var decoded: FrameResult? = null
    try {
      return withContext(reader) { frameAt(readback, position, precise).also { decoded = it } }
    } catch (cancelled: CancellationException) {
      (decoded as? FrameResult.Success)?.image?.close()
      throw cancelled
    }
  }

  private suspend fun FrameExtractor.drawn(
    readback: Media3Readback,
    position: Duration,
    precise: Boolean,
  ): FrameExtractor.Frame {
    val positionsMs = readback.extractorPositionsMs(position)
    if (precise) positionsMs.dropLast(1).forEach { getFrame(it).awaitFrame() }
    return getFrame(positionsMs.last()).awaitFrame()
  }

  private suspend fun FrameExtractor.frameAt(
    readback: Media3Readback,
    position: Duration,
    precise: Boolean,
  ): FrameResult =
    try {
      val frame = drawn(readback, position, precise)
      val owned =
        frame.bitmap.copy(frame.bitmap.config ?: Bitmap.Config.ARGB_8888, false)
          ?: return FrameResult.Failure(
            FilmstripError.Underlying(null, NO_COPY),
          )
      FrameResult.Success(
        image = PlatformImage(owned),
        presentationTime = readback.compositionTimeOf(frame.presentationTimeMs),
      )
    } catch (cancelled: CancellationException) {
      currentCoroutineContext().ensureActive()
      FrameResult.Failure(
        FilmstripError.Underlying(null, cancelled.message ?: CANCELLED),
      )
    } catch (
      @Suppress("TooGenericExceptionCaught") broken: Exception,
    ) {
      FrameResult.Failure(broken.asFailure())
    }

  private companion object {
    const val THREAD_NAME = "filmstrip-thumbnail"
    const val NO_CLIP = "The composition draws nothing at that time, so there is no frame to render."
    const val NO_COPY = "The decoded frame could not be copied, so there is no frame to hand on."
    const val CANCELLED = "media3 cancelled the extraction before it produced a frame."

    val DIRECT = Executor { command -> command.run() }

    suspend fun ListenableFuture<FrameExtractor.Frame>.awaitFrame(): FrameExtractor.Frame =
      suspendCancellableCoroutine { continuation ->
        addListener(
          {
            try {
              continuation.resume(get()) { _, _, _ -> }
            } catch (
              @Suppress("TooGenericExceptionCaught")
              broken: Exception,
            ) {
              continuation.resumeWithException(broken)
            }
          },
          DIRECT,
        )
      }

    fun ThumbnailRequest.lowersWith(other: ThumbnailRequest): Boolean =
      heightPx == other.heightPx &&
        effectsRevision == other.effectsRevision &&
        exportSpec == other.exportSpec &&
        composition == other.composition
  }
}
