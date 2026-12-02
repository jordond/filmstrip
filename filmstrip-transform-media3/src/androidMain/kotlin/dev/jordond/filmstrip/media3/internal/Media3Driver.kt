package dev.jordond.filmstrip.media3.internal

import android.content.Context
import android.os.Build
import androidx.media3.inspector.MediaExtractorCompat
import androidx.media3.transformer.Composition
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.fileExtension
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.bounds.gainmapLimit
import dev.jordond.filmstrip.media3.internal.bounds.open
import dev.jordond.filmstrip.media3.internal.bounds.readClips
import dev.jordond.filmstrip.media3.internal.bounds.videoTrackIndex
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.transform.internal.ExportDriver
import dev.jordond.filmstrip.transform.internal.probe.OpeningRead
import dev.jordond.filmstrip.transform.internal.probe.ProcessProbe
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class Media3Driver(
  private val prober: MediaProber,
  private val components: EngineComponents,
  private val drawsYuvTarget: () -> Boolean? = ::deviceDrawsYuvTarget,
) : ExportDriver {
  private val yuvTarget: Boolean? by lazy(drawsYuvTarget)

  override suspend fun capabilities(): DeviceCapabilities =
    processEncoders.read().keepingGradeOnly(Build.VERSION.SDK_INT) { yuvTarget }

  override fun renderCapabilities(
    outputSize: Size,
    hdr: Boolean,
  ): RenderCapabilities = media3RenderCapabilities(hdr)

  override fun toneMapLimit(sdrSources: List<MediaSource>): String? = hdrDrawLimit(Build.VERSION.SDK_INT) { yuvTarget }

  override fun solidGradeLimit(): String? = gainmapLimit(Build.VERSION.SDK_INT)

  override fun unclaimed(specId: EffectId): String =
    "No resolver claimed $specId on the Android backend. Add the artifact that defines it, or a " +
      "resolver that recognises RenderApi.OpenGlEs."

  override suspend fun syncSampleAtOrBefore(
    source: MediaSource,
    cut: Duration,
  ): OpeningRead = OpeningRead.At(syncSampleOf(source, cut))

  private suspend fun syncSampleOf(
    source: MediaSource,
    cut: Duration,
  ): Duration? {
    if (source.heldFor != null) return null

    return withContext(Dispatchers.IO) {
      val extractor = MediaExtractorCompat()
      try {
        if (!extractor.open(source)) return@withContext null
        val track = extractor.videoTrackIndex() ?: return@withContext null
        extractor.selectTrack(track)
        extractor.seekTo(cut.inWholeMicroseconds, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)

        val sampleTime = extractor.sampleTime
        if (sampleTime < 0) return@withContext null

        val opening = sampleTime.microseconds
        opening.takeIf { it <= cut }
      } catch (unreadable: IOException) {
        null
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (unopened: RuntimeException) {
        null
      } finally {
        extractor.release()
      }
    }
  }

  override fun export(
    resolved: ResolvedComposition,
    to: MediaSink,
  ): Flow<ExportStatus> =
    flow {
      val run =
        when (val prepared = prepare(resolved, resolved.readClips(ownsAudioSpeed = true), to)) {
          is Preparation.Failed -> {
            flowOf(ExportStatus.Failure(prepared.error))
          }
          is Preparation.Ready -> {
            TransformerRun(
              context = prepared.context,
              prober = prober,
              components = components,
              resolved = resolved,
              composition = prepared.composition,
              destination = prepared.destination,
              copiedVideoEnd = resolved.copiedVideoEnd(),
            ).run()
          }
        }
      emitAll(run)
    }

  private fun prepare(
    resolved: ResolvedComposition,
    bounds: Media3ClipReads,
    to: MediaSink,
  ): Preparation {
    val android =
      FilmstripContext.get()
        ?: return Preparation.Failed(
          FilmstripError.ContextMissing(FilmstripContext.MISSING_CONTEXT),
        )

    val composition =
      try {
        resolved.toMedia3(bounds)
      } catch (failure: Media3LoweringFailure) {
        return Preparation.Failed(failure.error)
      }

    val extension = resolved.output.container.fileExtension(audioOnly = resolved.audio == AudioSpec.AudioOnly)
    return when (val destination = resolveDestination(android, to, extension)) {
      is DestinationResult.Failed -> Preparation.Failed(destination.error)
      is DestinationResult.Ready -> Preparation.Ready(android, composition, destination.destination)
    }
  }

  private sealed interface Preparation {
    class Ready(
      val context: Context,
      val composition: Composition,
      val destination: Media3Destination,
    ) : Preparation

    class Failed(
      val error: FilmstripError,
    ) : Preparation
  }
}

private val processEncoders = ProcessProbe { encoderCapabilities() }
