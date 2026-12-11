package dev.jordond.filmstrip.player.internal

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.RequiresApi
import androidx.media3.common.Effect
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.inspector.frame.FrameExtractor
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.preview.Media3Preview
import dev.jordond.filmstrip.media3.internal.preview.Media3Readback
import dev.jordond.filmstrip.media3.internal.preview.mixedInReadbackSourceFactory
import dev.jordond.filmstrip.media3.internal.preview.readbackSourceFactory
import dev.jordond.filmstrip.media3.internal.still.StillLimits
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.ReadbackCallback
import dev.jordond.filmstrip.player.ReadbackFrame
import dev.jordond.filmstrip.player.ReadbackResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

@OptIn(FilmstripImplementation::class)
internal class Media3FrameReadback(
  private val scope: CoroutineScope,
  private val context: Context,
  private val preview: () -> Media3Preview?,
  private val renderScale: () -> Float,
  private val revision: () -> Long,
  private val transfer: () -> HdrTransfer?,
  stillLimits: StillLimits = StillLimits(),
) : PreviewFrameReadback,
  HdrPreviewReadback {
  private val stills = Media3StillFrames(context, stillLimits)

  private val thread = HandlerThread(THREAD_NAME).apply { start() }
  private val handler = Handler(thread.looper)

  override fun requestFrame(
    position: Duration,
    callback: ReadbackCallback,
  ): Cancellable {
    val graph = preview() ?: return refuse(callback, NO_COMPOSITION)
    val at = graph.slotTimeOf(position)
    val lowered = graph.readbackAt(at, revision()) ?: return refuse(callback, NO_CLIP)
    val span = lowered.span
    val scale = renderScale()
    val request = Request(callback)

    val job =
      scope.launch {
        val outcome =
          try {
            lowered.mixedIn.forEachIndexed { index, picture -> drawMixedIn(picture, index, at, null) }
            if (lowered.span.still) {
              stillFrame(lowered, at, scale)
            } else {
              extract(lowered, lowered.effects, at, extractsHdr = false) { it.toReadback(lowered, scale) }
            }
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (
            @Suppress("TooGenericExceptionCaught") broken: Exception,
          ) {
            ReadbackResult.Failure(PlaybackError.Underlying(null, broken.failureDetail()))
          }
        request.settle(outcome)
      }

    return Cancellable {
      request.cancelled = true
      job.cancel()
    }
  }

  override suspend fun hdrFrameAt(position: Duration): HdrPreviewResult {
    val grade = transfer() ?: return hdrRefusal(NO_HDR_GRADE)
    hdrReadbackLimit(Build.VERSION.SDK_INT)?.let { return hdrRefusal(it) }
    val graph = preview() ?: return hdrRefusal(NO_COMPOSITION)
    val at = graph.slotTimeOf(position)
    val lowered = graph.readbackAt(at, revision()) ?: return hdrRefusal(NO_CLIP)
    val tap = HdrTap()
    return try {
      lowered.mixedIn.forEachIndexed { index, picture -> drawMixedIn(picture, index, at, grade) }
      val frame =
        if (lowered.span.still) {
          stills.renderHdr(lowered, at, grade, tap)
        } else {
          val shownMs = extractHdr(lowered, at, tap)
          withContext(Dispatchers.Default) { tap.frameAt(lowered.compositionTimeOf(shownMs), grade) }
        }
      HdrPreviewResult.Success(frame)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (
      @Suppress("TooGenericExceptionCaught") broken: Exception,
    ) {
      HdrPreviewResult.Failure(
        PlaybackError.Underlying(null, broken.failureDetail()),
      )
    }
  }

  @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
  private suspend fun extractHdr(
    lowered: Media3Readback,
    position: Duration,
    tap: HdrTap,
  ): Long = extract(lowered, lowered.effects + tap, position, extractsHdr = true) { it.presentationTimeMs }

  private suspend fun drawMixedIn(
    mixed: Media3Readback,
    index: Int,
    position: Duration,
    grade: HdrTransfer?,
  ) {
    when {
      !mixed.span.still -> {
        extract(
          mixed,
          mixed.effects,
          position,
          extractsHdr = grade != null,
          mixedInReadbackSourceFactory(context, index),
        ) { }
      }
      grade != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
        stills.renderHdr(mixed, position, grade, HdrTap())
      }
      else -> {
        stills.render(mixed, position).recycle()
      }
    }
  }

  private suspend fun <T> extract(
    lowered: Media3Readback,
    effects: List<Effect>,
    position: Duration,
    extractsHdr: Boolean,
    factory: MediaSource.Factory = readbackSourceFactory(context),
    read: (FrameExtractor.Frame) -> T,
  ): T =
    suspendCancellableCoroutine { continuation ->
      handler.post {
        if (!continuation.isActive) return@post
        val extractor = extractorOf(lowered, effects, extractsHdr, factory)
        var open = true

        fun close() {
          if (open) {
            open = false
            extractor.close()
          }
        }
        continuation.invokeOnCancellation { handler.post(::close) }
        val positionsMs = lowered.extractorPositionsMs(position)

        fun settle(outcome: Result<T>) {
          close()
          continuation.resumeWith(outcome)
        }

        fun draw(at: Int) {
          if (!open) return
          val future = extractor.getFrame(positionsMs[at])
          future.addListener(
            {
              if (at < positionsMs.lastIndex) {
                val led = runCatching { future.get() }
                handler.post { led.fold({ draw(at + 1) }, { settle(Result.failure(it)) }) }
              } else {
                val outcome = runCatching { read(future.get()) }
                handler.post { settle(outcome) }
              }
            },
            DIRECT,
          )
        }
        draw(0)
      }
    }

  private fun extractorOf(
    lowered: Media3Readback,
    effects: List<Effect>,
    extractsHdr: Boolean,
    factory: MediaSource.Factory,
  ): FrameExtractor =
    FrameExtractor
      .Builder(context, lowered.span.item)
      .setMediaSourceFactory(factory)
      .setEffects(effects)
      .setExtractHdrFrames(extractsHdr)
      .build()

  private fun Media3Preview.slotTimeOf(position: Duration): Duration =
    outputSlotTime(outputSlotOf(position, resolved.output.frameRate), resolved.output.frameRate)

  private fun hdrRefusal(message: String): HdrPreviewResult =
    HdrPreviewResult.Failure(PlaybackError.SourceUnreadable(message))

  private suspend fun stillFrame(
    lowered: Media3Readback,
    position: Duration,
    scale: Float,
  ): ReadbackResult {
    val drawn = stills.render(lowered, position)
    return ReadbackResult
      .Success(
        ReadbackFrame(
          pixels = drawn.toRgba(),
          size = Size(drawn.width, drawn.height),
          presentationTime = position,
          colorSpace = READBACK_COLOR_SPACE,
          renderScale = scale,
        ),
      ).also { drawn.recycle() }
  }

  fun dispose() {
    thread.quitSafely()
    stills.forget()
  }

  private class Request(
    private val callback: ReadbackCallback,
  ) {
    @Volatile
    var cancelled: Boolean = false

    private var settled = false

    fun settle(result: ReadbackResult) {
      if (settled || cancelled) return
      settled = true
      callback.onReadback(result)
    }
  }

  private fun refuse(
    callback: ReadbackCallback,
    message: String,
  ): Cancellable {
    callback.onReadback(ReadbackResult.Failure(PlaybackError.SourceUnreadable(message)))
    return Cancellable { }
  }

  private companion object {
    const val THREAD_NAME = "filmstrip-readback"
    const val NO_COMPOSITION = "No composition is loaded, so there is no frame to read back."
    const val NO_CLIP = "The composition draws nothing at that time, so there is no frame to read back."
    const val NO_HDR_GRADE = "The composition is on an SDR grade, so there are no HDR codes to read."

    val DIRECT = Executor { command -> command.run() }
  }
}

internal fun Media3Readback.extractorPositionsMs(position: Duration): List<Long> =
  listOfNotNull(span.shutterReferenceOf(position), position).map { span.positionIn(it).inWholeMilliseconds }

private fun FrameExtractor.Frame.toReadback(
  lowered: Media3Readback,
  scale: Float,
): ReadbackResult =
  ReadbackResult.Success(
    ReadbackFrame(
      pixels = bitmap.toRgba(),
      size = Size(bitmap.width, bitmap.height),
      presentationTime = lowered.compositionTimeOf(presentationTimeMs),
      colorSpace = READBACK_COLOR_SPACE,
      renderScale = scale,
    ),
  )

private val READBACK_COLOR_SPACE = ColorSpace.Bt709

private fun Bitmap.toRgba(): ByteArray {
  val colors = IntArray(width * height)
  getPixels(colors, 0, width, 0, 0, width, height)

  val pixels = ByteArray(colors.size * CHANNELS)
  for (index in colors.indices) {
    val color = colors[index]
    val base = index * CHANNELS
    pixels[base] = (color shr RED_SHIFT).toByte()
    pixels[base + 1] = (color shr GREEN_SHIFT).toByte()
    pixels[base + 2] = color.toByte()
    pixels[base + 3] = OPAQUE
  }
  return pixels
}

private const val CHANNELS = 4
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val OPAQUE = 0xFF.toByte()

internal fun hdrReadbackLimit(sdkInt: Int): String? =
  if (sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
    "media3 reads a preview frame back as HDR from API 34, and this device runs API $sdkInt."
  } else {
    null
  }
