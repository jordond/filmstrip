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
import dev.jordond.filmstrip.media3.internal.bounds.gainmapLimit
import dev.jordond.filmstrip.media3.internal.bounds.readClips
import dev.jordond.filmstrip.media3.internal.bounds.readExtractor
import dev.jordond.filmstrip.media3.internal.bounds.videoTrackIndex
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.deviceGlIsSurfaceless
import dev.jordond.filmstrip.media3.internal.route.exportRefusalOf
import dev.jordond.filmstrip.media3.internal.route.exportRouteLimit
import dev.jordond.filmstrip.media3.internal.route.exportRouteOf
import dev.jordond.filmstrip.media3.internal.route.media3LayerLimit
import dev.jordond.filmstrip.media3.internal.transition.exportRouteLimit
import dev.jordond.filmstrip.media3.internal.transition.media3TransitionLimit
import dev.jordond.filmstrip.transform.internal.ExportDriver
import dev.jordond.filmstrip.transform.internal.negotiation.LayerAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.probe.OpeningRead
import dev.jordond.filmstrip.transform.internal.probe.ProcessProbe
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class Media3Driver(
  private val prober: MediaProber,
  private val components: EngineComponents,
  private val drawsYuvTarget: () -> Boolean? = ::deviceDrawsYuvTarget,
  private val routes: Media3RoutePicker,
) : ExportDriver {
  private val yuvTarget: Boolean? by lazy(drawsYuvTarget)

  override suspend fun capabilities(): DeviceCapabilities =
    processEncoders.read().keepingGradeOnly(Build.VERSION.SDK_INT) { yuvTarget }

  override fun renderCapabilities(
    outputSize: Size,
    hdr: Boolean,
  ): RenderCapabilities = media3RenderCapabilities(hdr)

  override fun toneMapLimit(sdrSources: List<MediaSource>): String? = hdrDrawLimit(Build.VERSION.SDK_INT) { yuvTarget }

  override fun transitionLimit(ask: TransitionAsk): String? =
    media3TransitionLimit(
      ask,
      ask.exportRouteLimit(routes, Build.VERSION.SDK_INT, ::deviceGlIsSurfaceless),
      Build.VERSION.SDK_INT,
    )

  override fun layerLimit(ask: LayerAsk): String? =
    media3LayerLimit(
      ask,
      ask.exportRouteLimit(routes, Build.VERSION.SDK_INT, ::deviceGlIsSurfaceless),
      Build.VERSION.SDK_INT,
    )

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

    return source.readExtractor {
      val track = videoTrackIndex() ?: return@readExtractor null
      selectTrack(track)
      seekTo(cut.inWholeMicroseconds, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)

      val sampleTime = sampleTime
      if (sampleTime < 0) return@readExtractor null

      val opening = sampleTime.microseconds
      opening.takeIf { it <= cut }
    }
  }

  override fun export(
    resolved: ResolvedComposition,
    to: MediaSink,
  ): Flow<ExportStatus> =
    flow {
      val run =
        when (val prepared = prepare(resolved, to)) {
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
              route = prepared.route,
            ).run()
          }
        }
      emitAll(run)
    }

  private suspend fun prepare(
    resolved: ResolvedComposition,
    to: MediaSink,
  ): Preparation {
    routes.exportRefusalOf(resolved)?.let { limit ->
      return Preparation.Failed(FilmstripError.Underlying(null, limit))
    }

    val android =
      FilmstripContext.get()
        ?: return Preparation.Failed(
          FilmstripError.ContextMissing(FilmstripContext.MISSING_CONTEXT),
        )
    val route = routes.exportRouteOf(resolved)

    val composition =
      try {
        resolved.toMedia3(resolved.readClips(ownsAudioSpeed = true), route)
      } catch (failure: Media3LoweringFailure) {
        return Preparation.Failed(failure.error)
      }

    val extension = resolved.output.container.fileExtension(audioOnly = resolved.audio == AudioSpec.AudioOnly)
    return when (val destination = resolveDestination(android, to, extension)) {
      is DestinationResult.Failed -> Preparation.Failed(destination.error)
      is DestinationResult.Ready -> Preparation.Ready(android, composition, destination.destination, route)
    }
  }

  private sealed interface Preparation {
    class Ready(
      val context: Context,
      val composition: Composition,
      val destination: Media3Destination,
      val route: Media3Route,
    ) : Preparation

    class Failed(
      val error: FilmstripError,
    ) : Preparation
  }
}

private val processEncoders = ProcessProbe { encoderCapabilities() }
