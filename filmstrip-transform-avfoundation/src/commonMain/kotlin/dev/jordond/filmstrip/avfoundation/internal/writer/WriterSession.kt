package dev.jordond.filmstrip.avfoundation.internal.writer

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.media.FrameRate
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderOutput
import platform.AVFoundation.AVAssetReaderStatusFailed
import platform.AVFoundation.AVAssetWriter
import platform.AVFoundation.AVAssetWriterInput
import platform.AVFoundation.AVAssetWriterStatusCompleted
import platform.AVFoundation.AVAssetWriterStatusWriting
import platform.AVFoundation.AVMediaTypeVideo
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMSampleBufferGetNumSamples
import platform.CoreMedia.CMSampleBufferGetPresentationTimeStamp
import platform.CoreMedia.CMSampleBufferRef
import platform.Foundation.NSError
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_t
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
internal class WriterPump(
  val input: AVAssetWriterInput,
  val output: AVAssetReaderOutput,
  val reportsProgress: Boolean,
  val read: () -> CMSampleBufferRef? = output::copyNextSampleBuffer,
  val append: (CMSampleBufferRef) -> Boolean = input::appendSampleBuffer,
  val failure: () -> FilmstripError? = { null },
)

internal sealed interface WriterOutcome {
  data object Completed : WriterOutcome

  class Failed(
    val error: FilmstripError,
  ) : WriterOutcome
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class WriterSession(
  private val reader: AVAssetReader,
  private val writer: AVAssetWriter,
  private val pumps: List<WriterPump>,
  private val outcome: CompletableDeferred<WriterOutcome>,
  private val queue: dispatch_queue_t,
  private val composition: AvComposition,
  private val clockFrameRate: FrameRate?,
  private val videoSlots: Long,
  private val copyVideoPackets: Int?,
  private val failure: (NSError?, FailingSide) -> FilmstripError,
) {
  @Volatile
  var writtenMicros = 0L
    private set

  private var drained = 0

  private var videoWritten = 0

  private var stoppedEarly = false

  private var readerFailure: NSError? = null

  @Volatile
  private var stopping = false

  private var finishing = false

  fun drive() {
    pumps.forEach(::drive)
  }

  suspend fun stop(wait: Duration = STOP_WAIT) {
    stopping = true
    val writerFinishing = CompletableDeferred<Boolean>()
    dispatch_async(queue) {
      if (!finishing) {
        if (writer.status == AVAssetWriterStatusWriting) writer.cancelWriting()
        reader.cancelReading()
      }
      writerFinishing.complete(finishing)
    }
    withTimeoutOrNull(wait) {
      if (writerFinishing.await()) outcome.await()
    }
  }

  private fun drive(pump: WriterPump) {
    pump.input.requestMediaDataWhenReadyOnQueue(queue) {
      while (!stopping && pump.input.isReadyForMoreMediaData()) {
        if (brokeEarly()) return@requestMediaDataWhenReadyOnQueue
        when (autoreleasepool { step(pump) }) {
          Step.Moved -> {}
          Step.Drained -> {
            finish(pump)
            return@requestMediaDataWhenReadyOnQueue
          }
          Step.Rejected -> {
            failOnWriter()
            return@requestMediaDataWhenReadyOnQueue
          }
        }
      }
    }
  }

  private fun brokeEarly(): Boolean {
    if (stopping || outcome.isCompleted) return true
    val broken = composition.chainFailure() ?: pumps.firstNotNullOfOrNull { it.failure() } ?: return false
    if (writer.status == AVAssetWriterStatusWriting) writer.cancelWriting()
    reader.cancelReading()
    outcome.complete(WriterOutcome.Failed(broken))
    return true
  }

  private fun step(pump: WriterPump): Step {
    val video = pump.input.mediaType == AVMediaTypeVideo
    if (video && copyVideoPackets != null && videoWritten >= copyVideoPackets) {
      stoppedEarly = true
      return Step.Drained
    }
    val buffer: CMSampleBufferRef? = pump.read()
    if (buffer == null) {
      readerFailure = reader.error.takeIf { reader.status == AVAssetReaderStatusFailed }
      return Step.Drained
    }
    if (clockFrameRate != null && video) {
      val slot = outputSlotOf(CMSampleBufferGetPresentationTimeStamp(buffer).toDuration(), clockFrameRate)
      if (slot >= videoSlots) {
        CFRelease(buffer)
        stoppedEarly = true
        return Step.Drained
      }
    }
    val appended = pump.append(buffer)
    if (appended && video) videoWritten += CMSampleBufferGetNumSamples(buffer).toInt()
    if (appended && pump.reportsProgress) {
      writtenMicros = CMSampleBufferGetPresentationTimeStamp(buffer).toDuration().inWholeMicroseconds
    }
    CFRelease(buffer)
    return if (appended) Step.Moved else Step.Rejected
  }

  private fun finish(pump: WriterPump) {
    if (writer.status != AVAssetWriterStatusWriting) {
      failOnWriter()
      return
    }

    pump.input.markAsFinished()
    drained++
    if (drained < pumps.size) return
    if (stopping) return

    val drainFailure = reader.error.takeIf { reader.status == AVAssetReaderStatusFailed }
    if (drainFailure != null) {
      writer.cancelWriting()
      outcome.complete(WriterOutcome.Failed(failure(drainFailure, FailingSide.Reader)))
      return
    }

    if (stoppedEarly) {
      reader.cancelReading()
    }

    if (brokeEarly()) return

    finishing = true
    writer.finishWritingWithCompletionHandler {
      outcome.complete(
        if (writer.status == AVAssetWriterStatusCompleted) {
          WriterOutcome.Completed
        } else {
          WriterOutcome.Failed(failure(writer.error, FailingSide.Writer))
        },
      )
    }
  }

  private fun failOnWriter() {
    if (brokeEarly()) return
    val reason =
      readerFailure?.let { failure(it, FailingSide.Reader) }
        ?: writer.error?.let { failure(it, FailingSide.Writer) }
        ?: FilmstripError.Underlying(null, WRITER_GAVE_NO_ERROR)
    if (writer.status == AVAssetWriterStatusWriting) writer.cancelWriting()
    reader.cancelReading()
    outcome.complete(WriterOutcome.Failed(reason))
  }

  private enum class Step {
    Moved,
    Drained,
    Rejected,
  }
}

private const val WRITER_GAVE_NO_ERROR = "The writer rejected a sample or stopped writing and reported no error."

private val STOP_WAIT = 30.seconds
