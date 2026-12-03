@file:OptIn(ExperimentalForeignApi::class)

package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.transform.internal.audio.KernelChain
import dev.jordond.filmstrip.transform.internal.audio.timelineFrameOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedAudioEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.free
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import platform.CoreAudioTypes.AudioBufferList
import platform.CoreAudioTypes.AudioStreamBasicDescription
import platform.CoreAudioTypes.kAudioFormatFlagIsFloat
import platform.CoreAudioTypes.kAudioFormatFlagIsNonInterleaved
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreMedia.CMItemCount
import platform.CoreMedia.CMItemCountVar
import platform.CoreMedia.CMTimeRange
import platform.MediaToolbox.MTAudioProcessingTapCallbacks
import platform.MediaToolbox.MTAudioProcessingTapCreate
import platform.MediaToolbox.MTAudioProcessingTapFlags
import platform.MediaToolbox.MTAudioProcessingTapFlagsVar
import platform.MediaToolbox.MTAudioProcessingTapGetSourceAudio
import platform.MediaToolbox.MTAudioProcessingTapGetStorage
import platform.MediaToolbox.MTAudioProcessingTapRef
import platform.MediaToolbox.MTAudioProcessingTapRefVar
import platform.MediaToolbox.kMTAudioProcessingTapCallbacksVersion_0
import platform.MediaToolbox.kMTAudioProcessingTapCreationFlag_PreEffects
import platform.MediaToolbox.kMTAudioProcessingTapFlag_EndOfStream
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

internal class TapSpan(
  val range: TimeRange,
  val effects: List<ResolvedAudioEffect>,
  val gain: ResolvedGain? = null,
)

internal class TapMix(
  val effects: List<ResolvedAudioEffect>,
  val carriesAdditive: Boolean,
)

internal class AvKernelTap(
  spans: List<TapSpan>,
  mix: TapMix? = null,
) {
  @Volatile
  private var spans: List<TapSpan> = spans.sortedBy { it.range.start }

  @Volatile
  private var mix: TapMix? = mix

  @Volatile
  var onFailure: ((FilmstripError) -> Unit)? = null

  @Volatile
  private var stage: TapStage? = null

  @Volatile
  var blocks: Long = 0
    private set

  @Volatile
  var failure: FilmstripError? = null
    private set

  fun swap(
    spans: List<TapSpan>,
    mix: TapMix? = this.mix,
  ) {
    val sorted = spans.sortedBy { it.range.start }
    this.spans = sorted
    this.mix = mix
    stage?.swap(sorted, mix)
  }

  internal fun prepare(
    maxFrames: Int,
    format: AudioStreamBasicDescription,
  ) {
    stage = TapStage.of(spans, mix, maxFrames, format)
  }

  internal fun unprepare() {
    stage = null
  }

  internal fun process(
    tap: MTAudioProcessingTapRef?,
    frames: CMItemCount,
    buffers: CPointer<AudioBufferList>?,
    framesOut: CPointer<CMItemCountVar>?,
    flagsOut: CPointer<MTAudioProcessingTapFlagsVar>?,
    scratch: TapScratch,
  ) {
    blocks++
    if (buffers == null) {
      framesOut?.pointed?.value = 0
      return
    }
    val running = stage.takeIf { failure == null }
    val written =
      try {
        running?.run(tap, frames.toInt(), buffers, scratch) ?: passedThrough(tap, frames.toInt(), buffers, scratch)
      } catch (broken: Exception) {
        val error = FilmstripError.Underlying(null, "$CLIP_EFFECTS_NOT_RUN ${broken.failureDetail()}")
        failure = error
        onFailure?.invoke(error)
        passedThrough(tap, frames.toInt(), buffers, scratch)
      }
    framesOut?.pointed?.value = maxOf(written, 0).toLong()
    flagsOut?.pointed?.value = scratch.flags.value
  }

  private fun passedThrough(
    tap: MTAudioProcessingTapRef?,
    frames: Int,
    buffers: CPointer<AudioBufferList>,
    scratch: TapScratch,
  ): Int = if (scratch.read(tap, frames, buffers)) scratch.frames.value.toInt() else 0
}

internal fun kernelTapOf(tap: AvKernelTap): MTAudioProcessingTapRef? =
  memScoped {
    val callbacks =
      alloc<MTAudioProcessingTapCallbacks>().apply {
        version = kMTAudioProcessingTapCallbacksVersion_0
        clientInfo = StableRef.create(TapStorage(tap)).asCPointer()
        `init` = staticCFunction(::tapInit)
        finalize = staticCFunction(::tapFinalize)
        prepare = staticCFunction(::tapPrepare)
        unprepare = staticCFunction(::tapUnprepare)
        process = staticCFunction(::tapProcess)
      }
    val out = alloc<MTAudioProcessingTapRefVar>()
    val status =
      MTAudioProcessingTapCreate(
        kCFAllocatorDefault,
        callbacks.ptr,
        kMTAudioProcessingTapCreationFlag_PreEffects,
        out.ptr,
      )
    if (status != 0) {
      callbacks.clientInfo?.asStableRef<TapStorage>()?.dispose()
      return null
    }
    out.value
  }

private class TapStorage(
  val tap: AvKernelTap,
) {
  val scratch = TapScratch()
}

internal class TapScratch {
  val flags: UIntVar = nativeHeap.alloc()
  val range: CMTimeRange = nativeHeap.alloc()
  val frames: CMItemCountVar = nativeHeap.alloc()

  fun free() {
    nativeHeap.free(flags)
    nativeHeap.free(range)
    nativeHeap.free(frames)
  }
}

private fun storageOf(tap: MTAudioProcessingTapRef?): TapStorage? =
  MTAudioProcessingTapGetStorage(tap)?.asStableRef<TapStorage>()?.get()

private fun tapInit(
  @Suppress("UNUSED_PARAMETER") tap: MTAudioProcessingTapRef?,
  clientInfo: COpaquePointer?,
  storageOut: CPointer<COpaquePointerVar>?,
) {
  storageOut?.pointed?.value = clientInfo
}

private fun tapFinalize(tap: MTAudioProcessingTapRef?) {
  val reference = MTAudioProcessingTapGetStorage(tap)?.asStableRef<TapStorage>() ?: return
  reference.get().scratch.free()
  reference.dispose()
}

private fun tapPrepare(
  tap: MTAudioProcessingTapRef?,
  maxFrames: CMItemCount,
  format: CPointer<AudioStreamBasicDescription>?,
) {
  val description = format?.pointed ?: return
  storageOf(tap)?.tap?.prepare(maxFrames.toInt(), description)
}

private fun tapUnprepare(tap: MTAudioProcessingTapRef?) {
  storageOf(tap)?.tap?.unprepare()
}

private fun tapProcess(
  tap: MTAudioProcessingTapRef?,
  frames: CMItemCount,
  @Suppress("UNUSED_PARAMETER") flags: MTAudioProcessingTapFlags,
  buffers: CPointer<AudioBufferList>?,
  framesOut: CPointer<CMItemCountVar>?,
  flagsOut: CPointer<MTAudioProcessingTapFlagsVar>?,
) {
  val storage = storageOf(tap) ?: return
  storage.tap.process(tap, frames, buffers, framesOut, flagsOut, storage.scratch)
}

internal const val CLIP_EFFECTS_NOT_RUN: String = "A clip's audio effects could not run."
