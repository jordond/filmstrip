package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.FilmstripBuild
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.FilmstripRegistrar
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.RegistrarId
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.diagnostics.BackendInfo
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effects.builtInEffects
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.internal.chainedProber
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media3.internal.Media3Driver
import dev.jordond.filmstrip.media3.internal.Media3Prober
import dev.jordond.filmstrip.media3.internal.deviceDrawsYuvTarget
import dev.jordond.filmstrip.media3.internal.failure.MEDIA3_BACKEND
import dev.jordond.filmstrip.transform.internal.PlannedExportEngine
import dev.jordond.filmstrip.transform.internal.compiledTransformVersion
import dev.jordond.filmstrip.transform.internal.copy.Mp4Copy
import dev.jordond.filmstrip.transform.internal.negotiation.ContainerSupport

/**
 * Registers the media3 export backend, so `plan`, `export` and `capabilities` work on Android.
 *
 * It also registers a prober that lists a source's audio tracks the way media3's own extractors read them, so `probe`
 * names the tracks an export can play, in the order it plays them by.
 *
 * The backend registers itself when its artifact is a dependency, so a builder only calls this with discovery turned
 * off. A second call on the same builder does nothing.
 *
 * @return This builder.
 */
public fun FilmstripBuilder.media3Backend(): FilmstripBuilder = install(Media3Registrar())

internal class Media3Registrar : FilmstripRegistrar {
  override val id: RegistrarId = RegistrarId("filmstrip-transform-media3")

  override fun version(): String = FilmstripBuild.COMPILED_VERSION

  override fun transformVersion(): String = compiledTransformVersion()

  override fun register(builder: FilmstripBuilder) {
    builder
      .builtInEffects()
      .addExportEngineFactory { components -> media3ExportEngine(components) }
      .addMediaProberFactory { Media3Prober() }
      .addBackendInfo(BackendInfo(name = MEDIA3_BACKEND, artifact = "dev.jordond.filmstrip:filmstrip-transform-media3"))
  }
}

/**
 * Builds the engine every media3 lowering goes through.
 *
 * The preview calls this too, so a previewed edit and an exported one negotiate against the same
 * codec ladder, the same parity table and the same copy rules.
 *
 * @param components The components the owning `Filmstrip` was built with, whose resolvers lower each
 *   effect spec to something media3 can run.
 * @param prober Reads what each source is. The probers in [components] by default.
 * @param drawsYuvTarget Whether this device's OpenGL ES offers `EXT_YUV_target`, which media3 draws an HDR source
 *   through, or null where that is not known. Asked of the device by default.
 * @return An engine that plans, resolves and exports on media3.
 */
@InternalFilmstripApi
public fun media3ExportEngine(
  components: EngineComponents,
  prober: MediaProber = chainedProber(components),
  drawsYuvTarget: () -> Boolean? = ::deviceDrawsYuvTarget,
): PlannedExportEngine =
  PlannedExportEngine(
    backend = Media3Driver(prober, components, drawsYuvTarget),
    prober = prober,
    resolvers = components.effectResolvers,
    audioResolvers = components.audioEffectResolvers,
    parity = MEDIA3_PARITY,
    ladder = MEDIA3_LADDER,
    // Transformer names no MIME type on a copy and muxes the source's own samples across, so no
    // encoder is opened.
    supportsCopy = true,
    // Every export here writes mp4, so a copy is allowed for exactly what mp4 carries.
    muxerAccepts = { info -> Mp4Copy.accepts(info) },
    copyLimit = ::media3CopyLimit,
    containers = MEDIA3_CONTAINERS,
  )

// media3's muxers write ISO BMFF MP4 only, so a MOV or WebM export is refused when it is planned.
internal val MEDIA3_CONTAINERS: ContainerSupport = ContainerSupport.Mp4Only

/**
 * The blocker media3 puts on copying [info]'s streams, or null when it can copy them.
 *
 * A source whose pixels are not square is blocked with [CopyBlocker.NonSquarePixels]. media3's own limit: its
 * Transformer re-encodes such a source to square pixels on one sequence, and on the two a copy with audio and video
 * lowers to it writes the samples across with no such check. Blocking the copy puts both on the transcode.
 */
internal fun media3CopyLimit(info: MediaInfo): CopyBlocker? {
  val video = info.video ?: return null
  return if (video.pixelAspectRatio == SQUARE_PIXELS) null else CopyBlocker.NonSquarePixels
}

private const val SQUARE_PIXELS = 1f

private val MEDIA3_LADDER: List<VideoCodec> = listOf(VideoCodec.H264, VideoCodec.Hevc)

private val MEDIA3_PARITY: Map<EffectId, EffectParity> =
  mapOf(
    EffectIds.ROTATE to EffectParity.Exact,
    EffectIds.FLIP to EffectParity.Exact,
    EffectIds.CROP to EffectParity.Exact,
    EffectIds.CROP_RECT to EffectParity.Exact,
    EffectIds.KEN_BURNS to EffectParity.Exact,
    EffectIds.SCALE to EffectParity.Exact,
    EffectIds.BRIGHTNESS to EffectParity.Exact,
    EffectIds.RGB_ADJUSTMENT to EffectParity.Exact,
    EffectIds.CONTRAST to EffectParity.Exact,
    EffectIds.SATURATION to EffectParity.Exact,
    EffectIds.HUE_ROTATE to EffectParity.Exact,
    EffectIds.SEPIA to EffectParity.Exact,
    EffectIds.INVERT to EffectParity.Exact,
    EffectIds.COLOR_MATRIX to EffectParity.Exact,
    EffectIds.IMAGE_OVERLAY to EffectParity.Exact,
    EffectIds.GAUSSIAN_BLUR to EffectParity.Exact,
    EffectIds.VIGNETTE to EffectParity.Exact,
    EffectIds.TEXT_OVERLAY to EffectParity.Approximate,
  )
