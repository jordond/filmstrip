package dev.jordond.filmstrip.media3.internal

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.muxer.Muxer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.TransformationRequest
import androidx.media3.transformer.Transformer
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.diagnostics.attachFailure
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.toSourceOrNull
import dev.jordond.filmstrip.media3.internal.bounds.ChosenTrackAssetLoaderFactory
import dev.jordond.filmstrip.media3.internal.bounds.CopyTarget
import dev.jordond.filmstrip.media3.internal.bounds.HiddenPixelAspect
import dev.jordond.filmstrip.media3.internal.bounds.SrgbPictureProcessors
import dev.jordond.filmstrip.media3.internal.encoder.EncoderColor
import dev.jordond.filmstrip.media3.internal.encoder.MeasuredEncoderColor
import dev.jordond.filmstrip.media3.internal.encoder.encoderFactory
import dev.jordond.filmstrip.media3.internal.encoder.keyFrameReport
import dev.jordond.filmstrip.media3.internal.encoder.keyFrameSecondsOf
import dev.jordond.filmstrip.media3.internal.encoder.pinnedEncoderFactory
import dev.jordond.filmstrip.media3.internal.encoder.retagReport
import dev.jordond.filmstrip.media3.internal.encoder.usesConstantBitrate
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.decoderSampledProcessors
import dev.jordond.filmstrip.media3.internal.route.exportProcessors
import dev.jordond.filmstrip.media3.internal.route.routeGrade
import dev.jordond.filmstrip.media3.internal.still.StillLimits
import dev.jordond.filmstrip.transform.internal.probe.readSources
import dev.jordond.filmstrip.transform.internal.remainingAt
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.stillLimitAdjustments
import dev.jordond.filmstrip.transform.internal.videoSlots
import dev.jordond.filmstrip.transform.internal.videoSlotsOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class TransformerRun(
  private val context: Context,
  private val prober: MediaProber,
  private val components: EngineComponents,
  private val resolved: ResolvedComposition,
  private val composition: Composition,
  private val destination: Media3Destination,
  private val copiedVideoEnd: Duration? = null,
  private val route: Media3Route,
) {
  @Volatile
  private var negotiated: TransformationRequest? = null

  @Volatile
  private var patching = false
  private val hiddenAspect = HiddenPixelAspect()

  private val writesWebm = resolved.output.container == Container.WebM

  private val probedFrameRate =
    resolved.tracks
      .flatMap { it.clips }
      .firstNotNullOfOrNull { it.info.video?.frameRate }
  private val stillLimits = StillLimits()

  private val copyMuxer =
    CopyEndMuxerFactory(
      sourceEnd = copiedVideoEnd,
      gridEnd =
        outputSlotTime(resolved.videoSlots, resolved.output.frameRate),
      end = if (writesWebm) CopyEnd.Webm else CopyEnd.Mp4,
    )

  private val encoders =
    EncoderColor(
      encoderFactory(
        context,
        resolved.output.bitrate,
        keyFrameSecondsOf(resolved.output),
        resolved.output.audioBitrate,
        usesConstantBitrate(resolved.output.videoCodec),
      ),
      { encoder ->
        pinnedEncoderFactory(
          context,
          encoder,
          resolved.output.bitrate,
          keyFrameSecondsOf(resolved.output),
          resolved.output.audioBitrate,
          usesConstantBitrate(resolved.output.videoCodec),
        )
      },
      MeasuredEncoderColor.Device,
      frameRate = resolved.output.frameRate,
      writesVpcC = !writesWebm,
    )

  fun run(): Flow<ExportStatus> =
    flow {
      val outcome = CompletableDeferred<Outcome>()
      val looper = LooperThread()
      var transformer: Transformer? = null

      try {
        when (val started = looper.run { start(outcome, looper.looper) }) {
          is Startup.Rejected -> {
            emit(ExportStatus.Failure(started.error))
          }
          is Startup.Running -> {
            transformer = started.transformer
            emit(ExportStatus.Started)
            emit(report(awaitOutcome(outcome, started.transformer, looper)))
          }
        }
      } finally {
        withContext(NonCancellable) {
          val abandoned = !outcome.isCompleted || patching
          transformer?.let { engine -> looper.run { if (abandoned) engine.cancel() } }
          if (abandoned) destination.discard()
          looper.close()
        }
      }
    }

  @OptIn(markerClass = [ExperimentalApi::class])
  private fun start(
    outcome: CompletableDeferred<Outcome>,
    looper: Looper,
  ): Startup {
    val transformer =
      Transformer
        .Builder(context)
        .apply {
          if (resolved.path != ExportPath.Copy) {
            if (resolved.audio != AudioSpec.AudioOnly) setVideoMimeType(resolved.output.videoCodec.toMimeType())
            resolved.output.audioCodec
              .toMimeType()
              ?.let(::setAudioMimeType)
            setMuxerFactory(encodeMuxer())
            drawingTurnedVideoUprightFor(resolved.output.container)
          } else {
            setMuxerFactory(copyMuxer)
          }
        }.setEncoderFactory(encoders)
        .setAssetLoaderFactory(
          ChosenTrackAssetLoaderFactory(
            context,
            CopyTarget(hiddenAspect, resolved.output.container, probedFrameRate).takeIf {
              resolved.path == ExportPath.Copy
            },
            stillLimits,
          ),
        ).apply {
          when (route) {
            Media3Route.Single -> {
              setVideoFrameProcessorFactory(SrgbPictureProcessors())
            }
            Media3Route.TwoInput -> {
              setFrameProcessorFactory(
                if (Build.VERSION.SDK_INT >= MEDIA3_TWO_LANE_MIN_SDK) {
                  exportProcessors(context, resolved.routeGrade)
                } else {
                  decoderSampledProcessors(context, resolved.routeGrade)
                },
              )
            }
          }
        }.setLooper(looper)
        .addListener(
          object : Transformer.Listener {
            override fun onCompleted(
              composition: Composition,
              result: ExportResult,
            ) {
              outcome.complete(Outcome.Completed)
            }

            override fun onError(
              composition: Composition,
              result: ExportResult,
              exception: ExportException,
            ) {
              outcome.complete(Outcome.Failed(exception))
            }

            override fun onFallbackApplied(
              composition: Composition,
              original: TransformationRequest,
              fallback: TransformationRequest,
            ) {
              negotiated = fallback
            }
          },
        ).build()

    return try {
      transformer.start(composition, destination.path)
      Startup.Running(transformer)
    } catch (rejected: IllegalArgumentException) {
      Startup.Rejected(FilmstripError.Underlying(null, "$REJECTED ${rejected.failureDetail()}"))
    } catch (rejected: IllegalStateException) {
      Startup.Rejected(FilmstripError.Underlying(null, "$REJECTED ${rejected.failureDetail()}"))
    }
  }

  private fun encodeMuxer(): Muxer.Factory {
    if (writesWebm) return Media3WebmMuxerFactory()
    val rate = resolved.output.frameRate
    return InAppMp4Muxer
      .Factory()
      .setVideoDurationUs(outputSlotTime(videoSlotsOf(resolved.duration, rate), rate).inWholeMicroseconds)
  }

  private suspend fun FlowCollector<ExportStatus>.awaitOutcome(
    outcome: CompletableDeferred<Outcome>,
    transformer: Transformer,
    looper: LooperThread,
  ): Outcome {
    val holder = ProgressHolder()
    val startedAt = SystemClock.elapsedRealtime()
    var reported = 0f

    while (true) {
      val finished = withTimeoutOrNull(PROGRESS_INTERVAL) { outcome.await() }
      if (finished != null) return finished

      val available = looper.run { transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE }
      val fraction = if (available) max(reported, (holder.progress / PERCENT).coerceIn(0f, 1f)) else reported
      if (fraction > reported) {
        reported = fraction
        emit(progress(fraction, (SystemClock.elapsedRealtime() - startedAt).milliseconds))
      }
    }
  }

  private fun progress(
    fraction: Float,
    elapsed: Duration,
  ): ExportStatus.Progress =
    ExportStatus.Progress(
      fraction = fraction,
      position = resolved.duration * fraction.toDouble(),
      estimatedRemaining = remainingAt(fraction, elapsed),
    )

  private suspend fun report(outcome: Outcome): ExportStatus =
    when (outcome) {
      is Outcome.Failed -> {
        destination.discard()
        val error =
          outcome.exception.toFilmstripError(resolved.output.videoCodec, resolved.readSources, destination.path)
        components.attachFailure(error, outcome.exception.platformFailure())
        ExportStatus.Failure(error)
      }
      is Outcome.Completed -> {
        patched() ?: published()
      }
    }

  private suspend fun patched(): ExportStatus? {
    patching = true
    val refusal = Media3Mp4Patch.patch(destination.path, resolved.output.container, hiddenAspect.format)
    patching = false
    if (refusal == null) return null
    destination.discard()
    return ExportStatus.Failure(FilmstripError.SinkUnwritable(destination.path, refusal))
  }

  private suspend fun published(): ExportStatus =
    when (val published = destination.publish()) {
      is Media3Destination.PublishResult.Failure -> ExportStatus.Failure(published.error)
      is Media3Destination.PublishResult.Success -> probed(published.output)
    }

  private suspend fun probed(output: MediaOutput): ExportStatus =
    when (val probe = output.toSourceOrNull()?.let { prober.probe(it) }) {
      null, is ProbeResult.Failure -> {
        ExportStatus.Failure(FilmstripError.SinkUnwritable(output.describe(), NOT_READABLE))
      }
      is ProbeResult.Success -> {
        val retagged = retagReport(resolved.path, encoders.retag)
        val spaced = keyFrameReport(resolved.path, encoders.videoEncoder, resolved.output.keyFrameSpacing)
        val adjustments =
          resolved.adjustments + stillLimits.reported().stillLimitAdjustments() + negotiatedAway() +
            listOfNotNull(retagged, spaced, copiedSilent(), copyMuxer.webmEnd)
        ExportStatus.Success(output, probe.info, adjustments)
      }
    }

  private fun copiedSilent(): Adjustment? =
    Adjustment(
      kind = AdjustmentKind.AudioDropped,
      requested = resolved.output.audioCodec.toString(),
      resolved = AudioCodec.None.toString(),
      message = COPY_AUDIO_SILENT,
    ).takeIf { copyMuxer.leftAudioOut }

  private fun negotiatedAway(): List<Adjustment> {
    if (resolved.path == ExportPath.Copy) return emptyList()
    val applied = negotiated ?: return emptyList()

    return buildList {
      val video = applied.videoMimeType?.takeIf { it != resolved.output.videoCodec.toMimeType() }
      if (video != null) {
        add(
          Adjustment(
            kind = AdjustmentKind.CodecFallback,
            requested = resolved.output.videoCodec.toString(),
            resolved = videoCodecName(video),
            message =
              "This device's encoder refused ${resolved.output.videoCodec}, so media3 encoded " +
                "${videoCodecName(video)} instead.",
          ),
        )
      }

      val audio = applied.audioMimeType?.takeIf { it != resolved.output.audioCodec.toMimeType() }
      if (audio != null) {
        add(
          Adjustment(
            kind = AdjustmentKind.CodecFallback,
            requested = resolved.output.audioCodec.toString(),
            resolved = audioCodecName(audio),
            message =
              "This device's encoder refused ${resolved.output.audioCodec}, so media3 encoded " +
                "${audioCodecName(audio)} instead.",
          ),
        )
      }

      val height = resolved.output.size.height
      if (applied.outputHeight != C.LENGTH_UNSET && applied.outputHeight != height) {
        add(
          Adjustment(
            kind = AdjustmentKind.ResolutionClamped,
            requested = "${resolved.output.size.width}x$height",
            resolved = "${applied.outputHeight}p",
            message =
              "The encoder did not accept a ${height}px frame, so media3 wrote " +
                "${applied.outputHeight}px instead.",
          ),
        )
      }

      if (resolved.hdr == ResolvedHdr.Keep && applied.hdrMode != Composition.HDR_MODE_KEEP_HDR) {
        add(
          Adjustment(
            kind = AdjustmentKind.HdrToneMapped,
            requested = HdrMode.KeepHdr.name,
            resolved = HdrMode.ToneMapToSdr.name,
            message = "The encoder this device chose cannot write HDR, so media3 tone-mapped to SDR.",
          ),
        )
      }
    }
  }

  private fun MediaOutput.describe(): String =
    when (val arm = this) {
      is MediaOutput.Uri -> arm.uri
      is MediaOutput.File, is MediaOutput.ObjectUrl, is MediaOutput.Download -> destination.path
    }

  private sealed interface Outcome {
    data object Completed : Outcome

    class Failed(
      val exception: ExportException,
    ) : Outcome
  }

  private sealed interface Startup {
    class Running(
      val transformer: Transformer,
    ) : Startup

    class Rejected(
      val error: FilmstripError,
    ) : Startup
  }

  private companion object {
    val PROGRESS_INTERVAL = 500L.milliseconds
    const val PERCENT = 100f

    const val NOT_READABLE =
      "media3 reported success but the output could not be read back, so nothing usable was written."

    const val REJECTED = "media3 refused to start this export."
  }
}

private class LooperThread : AutoCloseable {
  private val thread = HandlerThread("filmstrip-transformer").apply { start() }

  val looper: Looper = thread.looper

  private val handler = Handler(looper)

  suspend fun <T> run(block: () -> T): T =
    suspendCancellableCoroutine { continuation ->
      handler.post { continuation.resumeWith(runCatching(block)) }
    }

  override fun close() {
    thread.quitSafely()
  }
}
