package dev.jordond.filmstrip.media3

import androidx.media3.common.MimeTypes
import androidx.media3.muxer.Mp4Muxer
import dev.jordond.filmstrip.FilmstripBuild
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.FilmstripRegistrar
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.RegistrarId
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.diagnostics.BackendInfo
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effects.builtInEffects
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.internal.chainedProber
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media3.internal.Media3Driver
import dev.jordond.filmstrip.media3.internal.Media3Prober
import dev.jordond.filmstrip.media3.internal.deviceDrawsYuvTarget
import dev.jordond.filmstrip.media3.internal.failure.MEDIA3_BACKEND
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_CONFIG
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.media3Routes
import dev.jordond.filmstrip.transform.internal.PlannedExportEngine
import dev.jordond.filmstrip.transform.internal.compiledTransformVersion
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
 * It draws on media3's default single input pipeline, which refuses a plan that draws two pictures at once. Call the
 * overload that takes a [Media3Config] to choose another pipeline.
 *
 * @return This builder.
 */
public fun FilmstripBuilder.media3Backend(): FilmstripBuilder = install(Media3Registrar())

/**
 * Sets how the media3 backend draws, then registers the backend.
 *
 * The backend reads [config] when the instance first needs it, so this call can go anywhere in the block, with
 * discovery on or off. A later call replaces an earlier config and registers no second backend.
 *
 * ```kotlin
 * val filmstrip = Filmstrip {
 *   media3Backend(Media3Config(pipeline = Media3Pipeline.FrameProcessor))
 * }
 * ```
 *
 * @param config How the backend draws.
 * @return This builder.
 */
public fun FilmstripBuilder.media3Backend(config: Media3Config): FilmstripBuilder =
  option(MEDIA3_CONFIG, config).media3Backend()

internal class Media3Registrar(
  private val routes: Media3RoutePicker?,
) : FilmstripRegistrar {
  constructor() : this(null)

  override val id: RegistrarId = RegistrarId("filmstrip-transform-media3")

  override fun version(): String = FilmstripBuild.COMPILED_VERSION

  override fun transformVersion(): String = compiledTransformVersion()

  override fun register(builder: FilmstripBuilder) {
    val picker = routes?.let { lazyOf(it) } ?: builder.media3Routes()
    builder
      .builtInEffects()
      .addExportEngineFactory { components -> media3ExportEngine(components, routes = picker.value) }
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
 * @param routes Picks the route each export draws through and names why two clips cannot mix on it.
 * @return An engine that plans, resolves and exports on media3.
 */
@InternalFilmstripApi
public fun media3ExportEngine(
  components: EngineComponents,
  prober: MediaProber = chainedProber(components),
  drawsYuvTarget: () -> Boolean? = ::deviceDrawsYuvTarget,
  routes: Media3RoutePicker,
): PlannedExportEngine =
  PlannedExportEngine(
    backend = Media3Driver(prober, components, drawsYuvTarget, routes),
    prober = prober,
    resolvers = components.effectResolvers,
    audioResolvers = components.audioEffectResolvers,
    parity = MEDIA3_PARITY,
    ladder = MEDIA3_LADDER,
    supportsCopy = true,
    containers = MEDIA3_CONTAINERS,
  )

internal val MEDIA3_CONTAINERS: ContainerSupport =
  ContainerSupport(
    writes = setOf(Container.Mp4, Container.Mov, Container.WebM),
    copies = setOf(Container.Mp4, Container.Mov, Container.WebM),
    limit = ::media3ContainerLimit,
    copyLimit = ::media3ContainerCopyLimit,
  )

internal fun media3ContainerLimit(
  container: Container,
  video: VideoCodec?,
  audio: AudioCodec,
  hdr: Boolean,
): String? =
  when (container) {
    Container.WebM -> {
      if (video == VideoCodec.Av1) "media3's WebmMuxer does not write AV1 video into $container files." else null
    }
    Container.Mp4, Container.Mov -> {
      val mime = carriedMimeOf(audio)
      if (mime != null && mime !in Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES) {
        "media3's Mp4Muxer does not write $audio audio into $container files."
      } else {
        null
      }
    }
  }

internal fun media3ContainerCopyLimit(
  container: Container,
  info: MediaInfo,
): String? =
  if (container == Container.WebM && (info.video?.pixelAspectRatio ?: 1f) != 1f) {
    "media3's WebmMuxer writes no pixel aspect, so a source with non-square pixels is not copied into $container files."
  } else {
    null
  }

internal fun carriedMimeOf(codec: AudioCodec): String? =
  when (codec) {
    AudioCodec.Aac -> MimeTypes.AUDIO_AAC
    AudioCodec.Alac -> MimeTypes.AUDIO_ALAC
    AudioCodec.Opus -> MimeTypes.AUDIO_OPUS
    AudioCodec.Mp3 -> MimeTypes.AUDIO_MPEG
    AudioCodec.Flac -> MimeTypes.AUDIO_FLAC
    AudioCodec.Vorbis -> MimeTypes.AUDIO_VORBIS
    AudioCodec.Auto, AudioCodec.None -> null
  }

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
