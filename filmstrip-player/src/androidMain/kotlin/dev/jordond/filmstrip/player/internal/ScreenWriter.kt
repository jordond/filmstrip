package dev.jordond.filmstrip.player.internal

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.video.AsyncFrame
import androidx.media3.common.video.Frame
import androidx.media3.common.video.FrameProcessor
import androidx.media3.common.video.FrameWriter
import androidx.media3.common.video.HardwareBufferFrame
import androidx.media3.common.video.SyncFenceWrapper
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.decoderSampledProcessors
import java.util.concurrent.Executor
import kotlin.math.abs

@ExperimentalApi
internal fun previewProcessors(
  context: Context,
  grade: RouteGrade,
  onScreen: (presentationTimeUs: Long, displayTimeNs: Long, releaseTimeNs: Long) -> Unit = { _, _, _ -> },
  gate: RouteSeekGate? = null,
  drawsToSurface: () -> Boolean = { true },
  onStream: (Int) -> Unit = {},
  output: RouteOutput = RouteOutput(),
  waitsForNext: (contentTimeUs: Long) -> Boolean = { false },
  playing: () -> Boolean = { true },
): FrameProcessor.Factory =
  ScreenProcessors(
    decoderSampledProcessors(context, grade),
    onScreen,
    gate,
    drawsToSurface,
    onStream,
    output,
    waitsForNext,
    playing,
  )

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
  private val screenOutput: RouteOutput,
  private val waitsForNext: (Long) -> Boolean,
  private val playing: () -> Boolean,
) : FrameProcessor.Factory {
  override fun create(
    output: FrameWriter,
    listenerExecutor: Executor,
    listener: FrameProcessor.Listener,
  ): FrameProcessor {
    val hides = { contentTimeUs: Long, displayTimeNs: Long ->
      gate?.keepsBack(displayTimeNs, waitsForNext(contentTimeUs)) == true
    }
    val screen = ScreenWriter(output, onScreen, screenOutput, hides, playing)
    val processor = processors.create(screen, listenerExecutor, listener)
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
private class KeptScreenFrame(
  private val writer: FrameWriter,
  private val output: RouteOutput,
) {
  private var frame: AsyncFrame? = null

  private var dequeuedAt = 0

  private var configured: Pair<Format, Long>? = null

  fun configure(
    format: Format,
    usage: Long,
  ) {
    writer.configure(format, usage)
    val replaces = configured != format to usage
    configured = format to usage
    if (replaces) giveBack()
  }

  fun dequeue(
    wakeupExecutor: Executor,
    wakeupListener: Runnable,
  ): AsyncFrame? =
    output.steady {
      val replacements = output.replacements
      if (replacements != dequeuedAt) giveBack()
      dequeuedAt = replacements
      frame?.also { frame = null } ?: writer.dequeueInputFrame(wakeupExecutor, wakeupListener)
    }

  fun keep(
    frame: Frame,
    writeCompleteFence: SyncFenceWrapper?,
  ) {
    this.frame = AsyncFrame(frame, writeCompleteFence)
  }

  private fun giveBack() {
    frame?.let { writer.queueInputFrame(it.frame, it.acquireFence) }
    frame = null
  }
}

@ExperimentalApi
internal class ScreenWriter(
  private val writer: FrameWriter,
  private val onScreen: (Long, Long, Long) -> Unit,
  output: RouteOutput,
  private val hides: (contentTimeUs: Long, displayTimeNs: Long) -> Boolean,
  playing: () -> Boolean,
) : FrameWriter by writer {
  private val kept = KeptScreenFrame(writer, output)

  private val times = RepeatDisplayTimes(playing)

  override fun configure(
    format: Format,
    usage: Long,
  ) {
    kept.configure(screenFormatOf(format), usage)
  }

  override fun dequeueInputFrame(
    wakeupExecutor: Executor,
    wakeupListener: Runnable,
  ): AsyncFrame? = kept.dequeue(wakeupExecutor, wakeupListener)

  override fun queueInputFrame(
    frame: Frame,
    writeCompleteFence: SyncFenceWrapper?,
  ) {
    val handed = frame.displayTimeNs
    if (hides(frame.contentTimeUs, handed)) {
      kept.keep(frame, writeCompleteFence)
      return
    }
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
