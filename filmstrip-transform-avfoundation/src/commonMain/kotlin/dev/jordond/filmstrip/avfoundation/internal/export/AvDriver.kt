package dev.jordond.filmstrip.avfoundation.internal.export

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.AudioStretchFailure
import dev.jordond.filmstrip.avfoundation.internal.ClipAudioRender
import dev.jordond.filmstrip.avfoundation.internal.StretchedAudio
import dev.jordond.filmstrip.avfoundation.internal.acquire
import dev.jordond.filmstrip.avfoundation.internal.chain.lightMixKernelLimit
import dev.jordond.filmstrip.avfoundation.internal.chain.sdPrimariesKernelLimit
import dev.jordond.filmstrip.avfoundation.internal.chain.toneMapKernelLimit
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.interop.SAMPLE_TIMES_CAP
import dev.jordond.filmstrip.avfoundation.internal.interop.copyPacketsWithin
import dev.jordond.filmstrip.avfoundation.internal.interop.syncSampleAtOrBefore
import dev.jordond.filmstrip.avfoundation.internal.renderClipAudio
import dev.jordond.filmstrip.avfoundation.internal.urlOf
import dev.jordond.filmstrip.avfoundation.internal.writer.AvDestination
import dev.jordond.filmstrip.avfoundation.internal.writer.DestinationResult
import dev.jordond.filmstrip.avfoundation.internal.writer.WriterRun
import dev.jordond.filmstrip.avfoundation.internal.writer.avEncoderCapabilities
import dev.jordond.filmstrip.avfoundation.internal.writer.resolveDestination
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.effects.spatial.blurKernelLimit
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.fileExtension
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.transform.internal.ExportDriver
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketRead
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketWindow
import dev.jordond.filmstrip.transform.internal.negotiation.LayerAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.probe.OpeningRead
import dev.jordond.filmstrip.transform.internal.probe.ProcessProbe
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import kotlin.time.Duration
import dev.jordond.filmstrip.transform.internal.negotiation.layerLimit as sharedLayerLimit

internal class AvDriver(
  private val prober: MediaProber,
  private val components: EngineComponents,
  private val kernelLimit: () -> String? = { toneMapKernelLimit() },
  private val blurLimit: () -> String? = { blurKernelLimit() },
  private val lightMixLimit: () -> String? = { lightMixKernelLimit() },
  private val bytesRoot: String = AppleScratch.defaultRoot,
  private val syncSampleCap: Int = SAMPLE_TIMES_CAP,
  private val renderClip: suspend (ClipAudioRender) -> Unit = ::renderClipAudio,
) : ExportDriver {
  override suspend fun capabilities(): DeviceCapabilities = processEncoders.read()

  override fun renderCapabilities(
    outputSize: Size,
    hdr: Boolean,
  ): RenderCapabilities = coreImageRenderCapabilities(outputSize, hdr)

  override fun toneMapLimit(sdrSources: List<MediaSource>): String? = kernelLimit()

  @OptIn(ExperimentalFilmstripApi::class)
  override fun transitionLimit(ask: TransitionAsk): String? =
    when (ask.kind) {
      TransitionKind.Dissolve,
      is TransitionKind.FadeThrough,
      -> if (ask.hdr) lightMixLimit() else null
      is TransitionKind.Wipe,
      is TransitionKind.Slide,
      is TransitionKind.Push,
      -> null
      else -> error("No Apple limit for transition kind ${ask.kind}.")
    }

  override fun layerLimit(ask: LayerAsk): String? = sharedLayerLimit(ask)

  override fun fillLimit(fill: Fill): String? = if (fill is Fill.Blurred) blurLimit() else null

  override suspend fun syncSampleAtOrBefore(
    source: MediaSource,
    cut: Duration,
  ): OpeningRead =
    withContext(Dispatchers.Default) {
      SourceLeases().use { leases ->
        val url =
          try {
            withContext(Dispatchers.IO) { leases.urlOf(source, bytesRoot) }
          } catch (_: AvLoweringFailure) {
            return@withContext OpeningRead.At(null)
          } catch (_: MediaBytesFileFailure) {
            return@withContext OpeningRead.At(null)
          }
        val track =
          AVURLAsset(uRL = url, options = null)
            .tracksWithMediaType(AVMediaTypeVideo)
            .firstOrNull() as? AVAssetTrack
        try {
          OpeningRead.At(track?.syncSampleAtOrBefore(cut, syncSampleCap))
        } catch (failure: AvLoweringFailure) {
          OpeningRead.Failed(FilmstripError.SourceUnreadable(source.describe(), failure.error.message))
        }
      }
    }

  override suspend fun copyPackets(window: CopyPacketWindow): CopyPacketRead =
    withContext(Dispatchers.Default) {
      SourceLeases().use { leases ->
        try {
          val url = withContext(Dispatchers.IO) { leases.urlOf(window.source, bytesRoot) }
          val track =
            AVURLAsset(uRL = url, options = null)
              .tracksWithMediaType(AVMediaTypeVideo)
              .firstOrNull() as? AVAssetTrack
          track
            ?.copyPacketsWithin(window.from, window.to)
            ?.let { CopyPacketRead.Read(it) }
            ?: CopyPacketRead.Failed(UNLISTED_SAMPLES)
        } catch (failure: AvLoweringFailure) {
          CopyPacketRead.Failed(failure.error.message)
        } catch (failure: MediaBytesFileFailure) {
          CopyPacketRead.Failed(failure.message)
        }
      }
    }

  override fun unclaimed(specId: EffectId): String =
    "No resolver claimed $specId on the Apple backend. Add the artifact that defines it, or a " +
      "resolver that recognises RenderApi.CoreImage."

  override fun export(
    resolved: ResolvedComposition,
    to: MediaSink,
  ): Flow<ExportStatus> =
    flow {
      val stretched = StretchedAudio(bytesRoot, bakesEffects = true, render = renderClip)
      val leases = SourceLeases()
      val startsEarly = stretched.mayRender(resolved)
      if (startsEarly) emit(ExportStatus.Started)
      try {
        when (val prepared = withContext(Dispatchers.IO) { prepare(resolved, to, stretched, leases) }) {
          is Preparation.Failed -> {
            emit(ExportStatus.Failure(prepared.error))
          }
          is Preparation.Ready -> {
            emitAll(
              WriterRun(
                prober = prober,
                components = components,
                resolved = resolved,
                composition = prepared.composition,
                destination = prepared.destination,
                copyVideoPackets = resolved.copyPrefix?.count,
                announcesStart = !startsEarly,
              ).run(),
            )
          }
        }
      } finally {
        stretched.discard()
        leases.close()
      }
    }

  private suspend fun prepare(
    resolved: ResolvedComposition,
    to: MediaSink,
    stretched: StretchedAudio,
    leases: SourceLeases,
  ): Preparation {
    val composition: AvComposition
    try {
      leases.acquire(resolved, bytesRoot)
      stretched.renderAll(resolved, bytesRoot, leases)
      composition =
        resolved.toAvComposition(
          sdKernelLimit = { sdPrimariesKernelLimit() },
          bytesRoot = bytesRoot,
          stretched = stretched,
          writesCopy = true,
          leases = leases,
        )
    } catch (failure: AudioStretchFailure) {
      return Preparation.Failed(failure.error)
    } catch (failure: AvLoweringFailure) {
      return Preparation.Failed(failure.error)
    } catch (failure: MediaBytesFileFailure) {
      return Preparation.Failed(FilmstripError.SourceUnreadable(failure.source, failure.message))
    }

    val extension = resolved.output.container.fileExtension(audioOnly = resolved.audio == AudioSpec.AudioOnly)
    return when (val destination = resolveDestination(to, extension)) {
      is DestinationResult.Failed -> Preparation.Failed(destination.error)
      is DestinationResult.Ready -> Preparation.Ready(composition, destination.destination)
    }
  }

  private sealed interface Preparation {
    class Ready(
      val composition: AvComposition,
      val destination: AvDestination,
    ) : Preparation

    class Failed(
      val error: FilmstripError,
    ) : Preparation
  }
}

private val processEncoders = ProcessProbe { avEncoderCapabilities() }

internal fun coreImageRenderCapabilities(
  outputSize: Size,
  hdr: Boolean,
): RenderCapabilities =
  RenderCapabilities(
    api = RenderApi.Metal,
    supportsFragmentShader = true,
    supportsComputeShader = true,
    supportsHdr = hdr,
    colorSpaces = setOf(ColorSpace.Bt709, ColorSpace.Bt601, ColorSpace.Bt2020),
    maxTextureSize = maxOf(outputSize.width, outputSize.height, MAX_TEXTURE_FLOOR),
    features =
      buildSet {
        add(RenderFeature.MultipassRender)
        add(RenderFeature.TextRendering)
        add(RenderFeature.HdrToneMapping)
      },
  )

private const val MAX_TEXTURE_FLOOR = 8_192

private const val UNLISTED_SAMPLES =
  "The source's video samples could not be listed over the copy's window, and a copy that ends before its source " +
    "does counts the video it keeps by them."
