package dev.jordond.filmstrip.avfoundation.internal.writer

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.videoCompositionOutput
import dev.jordond.filmstrip.avfoundation.internal.failure.AVFOUNDATION_BACKEND
import dev.jordond.filmstrip.avfoundation.internal.interop.copyFormatHint
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TIMESCALE
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.diagnostics.attachFailure
import dev.jordond.filmstrip.diagnostics.platformFailure
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.export.ExportEstimate
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.probe.readSources
import dev.jordond.filmstrip.transform.internal.remainingAt
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.videoSlots
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderAudioMixOutput
import platform.AVFoundation.AVAssetReaderOutput
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetWriter
import platform.AVFoundation.AVAssetWriterInput
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.mediaTimeScale
import platform.AVFoundation.naturalTimeScale
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMFormatDescriptionRef
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber
import platform.darwin.dispatch_queue_create
import kotlin.math.max
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class WriterRun(
  private val prober: MediaProber,
  private val components: EngineComponents,
  private val resolved: ResolvedComposition,
  private val composition: AvComposition,
  private val destination: AvDestination,
  private val copyVideoPackets: Int? = null,
  private val announcesStart: Boolean = true,
) {
  private val queue = dispatch_queue_create(QUEUE_LABEL, attr = null)

  private val clockFrameRate: FrameRate? =
    resolved.output.frameRate.takeIf {
      resolved.path != ExportPath.Copy &&
        (!resolved.heldTail.isEmpty() || composition.drawnByCompositor || composition.timedByGrid)
    }

  fun run(): Flow<ExportStatus> = flow { collect() }

  private suspend fun FlowCollector<ExportStatus>.collect() {
    val outcome = CompletableDeferred<WriterOutcome>()
    var session: WriterSession? = null

    try {
      when (val started = start(outcome)) {
        is Startup.Rejected -> {
          emit(ExportStatus.Failure(started.error))
        }
        is Startup.Running -> {
          session = started.session
          if (announcesStart) emit(ExportStatus.Started)
          emit(report(awaitOutcome(outcome, started.session)))
        }
      }
    } finally {
      withContext(NonCancellable) {
        if (!outcome.isCompleted) {
          session?.stop()
          destination.discard()
        }
      }
    }
  }

  private fun start(outcome: CompletableDeferred<WriterOutcome>): Startup {
    shortOfSpace()?.let { return Startup.Rejected(it) }

    destination.discard()

    val asset = composition.composition
    val reader =
      memScoped {
        val failure = alloc<ObjCObjectVar<NSError?>>()
        AVAssetReader.assetReaderWithAsset(asset, error = failure.ptr)
          ?: return Startup.Rejected(
            failure.value?.toFilmstripError(FailingSide.Reader) ?: FilmstripError.Underlying(null, NO_READER),
          )
      }
    val writer =
      memScoped {
        val failure = alloc<ObjCObjectVar<NSError?>>()
        AVAssetWriter.assetWriterWithURL(
          destination.url,
          fileType = resolved.output.container.fileType,
          error = failure.ptr,
        )
          ?: return Startup.Rejected(
            failure.value?.toFilmstripError(FailingSide.Writer)
              ?: FilmstripError.SinkUnwritable(destination.path, NO_WRITER),
          )
      }

    val videoTracks = asset.tracksWithMediaType(AVMediaTypeVideo)
    val audioTracks = asset.tracksWithMediaType(AVMediaTypeAudio)
    val videoHint = videoTracks.copyFormatHint()
    val audioHint = audioTracks.copyFormatHint()

    val copies =
      resolved.path == ExportPath.Copy &&
        videoHint != null &&
        (audioTracks.isEmpty() || audioHint != null)

    val pumps =
      try {
        if (refusesFallbackEncode(resolved.path, copies, resolved.hdrTransfer)) {
          return Startup.Rejected(FilmstripError.Underlying(null, NO_HDR_COPY))
        }
        pumpsFor(videoTracks, audioTracks, copies, videoHint, audioHint)
      } finally {
        videoHint?.let { CFRelease(it) }
        audioHint?.let { CFRelease(it) }
      }

    if (pumps.isEmpty()) {
      return Startup.Rejected(
        FilmstripError.InvalidComposition(CompositionProblem.NothingToEncode, NOTHING_TO_WRITE, null, null),
      )
    }
    attach(reader, writer, pumps)?.let { return Startup.Rejected(it) }
    begin(reader, writer)?.let { return Startup.Rejected(it) }

    val session =
      WriterSession(
        reader = reader,
        writer = writer,
        pumps = pumps,
        outcome = outcome,
        queue = queue,
        composition = composition,
        clockFrameRate = clockFrameRate,
        videoSlots = resolved.videoSlots,
        copyVideoPackets = copyVideoPackets.takeIf { copies },
        failure = { error, side -> error.toFilmstripError(side) },
      )
    session.drive()
    return Startup.Running(session)
  }

  private fun pumpsFor(
    videoTracks: List<*>,
    audioTracks: List<*>,
    copies: Boolean,
    videoHint: CMFormatDescriptionRef?,
    audioHint: CMFormatDescriptionRef?,
  ): List<WriterPump> =
    buildList {
      if (videoTracks.isNotEmpty() && composition.videoComposition != null) {
        add(videoPump(videoTracks, copies, videoHint))
      }
      if (audioTracks.isNotEmpty()) audioPump(audioTracks, copies, audioHint)?.let(::add)
    }

  private fun videoPump(
    tracks: List<*>,
    copies: Boolean,
    hint: CMFormatDescriptionRef?,
  ): WriterPump {
    val input =
      AVAssetWriterInput(
        mediaType = AVMediaTypeVideo,
        outputSettings =
          if (copies) {
            null
          } else {
            videoWriterSettings(
              output = resolved.output,
              encodesHdr = composition.encodesHdr,
              transfer = composition.transfer,
              sourceFormat = hint,
            )
          },
        sourceFormatHint = hint.takeIf { copies },
      )
    input.mediaTimeScale = if (copies) (tracks.first() as AVAssetTrack).naturalTimeScale else MEDIA_TIMESCALE
    return WriterPump(input, videoOutput(tracks, copies), reportsProgress = true)
  }

  private fun audioPump(
    tracks: List<*>,
    copies: Boolean,
    hint: CMFormatDescriptionRef?,
  ): WriterPump? {
    val settings = if (copies) null else audioWriterSettings(resolved.output)
    if (settings == null && !copies) return null

    val input =
      AVAssetWriterInput(
        mediaType = AVMediaTypeAudio,
        outputSettings = settings,
        sourceFormatHint = hint.takeIf { copies },
      )
    val output = audioOutput(tracks, copies)
    if (copies) return WriterPump(input, output, reportsProgress = false)

    val effects = resolved.mixAudioEffects
    if (effects.isEmpty()) return WriterPump(input, output, reportsProgress = false)

    val mixed = MixAudioEffects(effects, pcmReaderFormat(resolved.output), output::copyNextSampleBuffer)
    return WriterPump(input, output, reportsProgress = false, read = mixed::next, failure = mixed::failure)
  }

  private fun attach(
    reader: AVAssetReader,
    writer: AVAssetWriter,
    pumps: List<WriterPump>,
  ): FilmstripError? {
    pumps.forEach { pump ->
      if (!reader.canAddOutput(pump.output)) return FilmstripError.Underlying(null, READER_REFUSED)
      if (!writer.canAddInput(pump.input)) return FilmstripError.NoEncoder(resolved.output.videoCodec, WRITER_REFUSED)
      reader.addOutput(pump.output)
      pump.input.expectsMediaDataInRealTime = false
      writer.addInput(pump.input)
    }
    return null
  }

  private fun begin(
    reader: AVAssetReader,
    writer: AVAssetWriter,
  ): FilmstripError? {
    if (!writer.startWriting()) return writer.error.toFilmstripError(FailingSide.Writer)
    writer.startSessionAtSourceTime(Duration.ZERO.toCMTime())

    if (!reader.startReading()) {
      writer.cancelWriting()
      return reader.error.toFilmstripError(FailingSide.Reader)
    }
    return null
  }

  private suspend fun FlowCollector<ExportStatus>.awaitOutcome(
    outcome: CompletableDeferred<WriterOutcome>,
    session: WriterSession,
  ): WriterOutcome {
    val startedAt = TimeSource.Monotonic.markNow()
    var reported = 0f

    while (true) {
      val finished = withTimeoutOrNull(PROGRESS_INTERVAL) { outcome.await() }
      if (finished != null) return finished

      val position = session.writtenMicros.microseconds
      val fraction =
        if (resolved.duration > Duration.ZERO) {
          max(reported, (position / resolved.duration).toFloat().coerceIn(0f, 1f))
        } else {
          reported
        }

      if (fraction > reported) {
        reported = fraction
        emit(progress(fraction, position, startedAt.elapsedNow()))
      }
    }
  }

  private fun progress(
    fraction: Float,
    position: Duration,
    elapsed: Duration,
  ): ExportStatus.Progress =
    ExportStatus.Progress(
      fraction = fraction,
      position = position,
      estimatedRemaining = remainingAt(fraction, elapsed),
    )

  private suspend fun report(outcome: WriterOutcome): ExportStatus =
    when (outcome) {
      is WriterOutcome.Failed -> {
        destination.discard()
        ExportStatus.Failure(outcome.error)
      }
      is WriterOutcome.Completed -> {
        probed()
      }
    }

  private suspend fun probed(): ExportStatus =
    when (val probe = prober.probe(destination.asSource())) {
      is ProbeResult.Failure -> ExportStatus.Failure(FilmstripError.SinkUnwritable(destination.path, NOT_READABLE))
      is ProbeResult.Success -> ExportStatus.Success(destination.output, probe.info, resolved.adjustments)
    }

  private fun videoOutput(
    tracks: List<*>,
    copies: Boolean,
  ): AVAssetReaderOutput =
    if (copies) {
      AVAssetReaderTrackOutput(track = tracks.first() as AVAssetTrack, outputSettings = null)
    } else {
      composition.videoCompositionOutput(tracks)
    }

  private fun audioOutput(
    tracks: List<*>,
    copies: Boolean,
  ): AVAssetReaderOutput =
    if (copies) {
      AVAssetReaderTrackOutput(track = tracks.first() as AVAssetTrack, outputSettings = null)
    } else {
      AVAssetReaderAudioMixOutput(
        audioTracks = tracks,
        audioSettings = pcmReaderSettings(resolved.output),
      ).apply { audioMix = composition.audioMix }
    }

  private fun shortOfSpace(): FilmstripError? {
    val bitrate = resolved.output.bitrate?.bitsPerSecond ?: return null
    val required =
      (bitrate * resolved.duration.inWholeMilliseconds / MILLIS_PER_SECOND) *
        HEADROOM_NUMERATOR / HEADROOM_DENOMINATOR / BITS_PER_BYTE
    val free =
      (
        NSFileManager.defaultManager
          .attributesOfFileSystemForPath(destination.path.parentDirectory(), error = null)
          ?.get(NSFileSystemFreeSize) as? NSNumber
      )?.longLongValue ?: return null

    return if (free < required) {
      FilmstripError.InsufficientStorage(required, "This export needs about $required bytes and $free are free.")
    } else {
      null
    }
  }

  private fun NSError?.toFilmstripError(side: FailingSide): FilmstripError =
    this
      ?.toFilmstripError(resolved.output.videoCodec, side, resolved.readSources, destination.path)
      ?.also { components.attachFailure(it, platformFailure(AVFOUNDATION_BACKEND, side.codecRole)) }
      ?: FilmstripError.Underlying(
        null,
        "AVFoundation refused to start and reported no error.",
      )

  private sealed interface Startup {
    class Running(
      val session: WriterSession,
    ) : Startup

    class Rejected(
      val error: FilmstripError,
    ) : Startup
  }

  private companion object {
    val PROGRESS_INTERVAL = 250L.milliseconds

    const val QUEUE_LABEL = "dev.jordond.filmstrip.export"
    const val MILLIS_PER_SECOND = 1_000L
    const val BITS_PER_BYTE = 8L
    const val HEADROOM_NUMERATOR = 13L
    const val HEADROOM_DENOMINATOR = 10L

    const val NO_READER = "AVFoundation could not open a reader over this composition."
    const val NO_WRITER = "AVFoundation could not open a writer at this destination."

    const val NO_HDR_COPY =
      "This export was planned as a copy so the HDR grade would ride across untouched, and " +
        "AVFoundation described none of the source's tracks well enough to copy. Re-encoding " +
        "would have written the grade this device cannot encode."
    const val READER_REFUSED = "The reader refused an output for this composition."
    const val WRITER_REFUSED = "The writer refused an input for these output settings."

    const val NOTHING_TO_WRITE =
      "This composition contributed no track the writer could take, so the export would write a " +
        "file with nothing in it."

    const val NOT_READABLE =
      "The writer reported success but the output could not be read back, so nothing usable was " +
        "written."
  }
}

private fun String.parentDirectory(): String = substringBeforeLast('/', missingDelimiterValue = ".").ifEmpty { "/" }
