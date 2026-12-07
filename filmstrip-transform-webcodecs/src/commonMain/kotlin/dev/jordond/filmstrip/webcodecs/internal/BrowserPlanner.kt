package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.audio.AudioEffectResolver
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.transform.internal.ExportGrade
import dev.jordond.filmstrip.transform.internal.ExportPlanner
import dev.jordond.filmstrip.transform.internal.LoweredExport
import dev.jordond.filmstrip.transform.internal.NegotiatedExport
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketRead
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketWindow
import dev.jordond.filmstrip.transform.internal.copy.Mp4Copy
import dev.jordond.filmstrip.transform.internal.copy.withFallbackCopyPackets
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.layerLimit
import dev.jordond.filmstrip.transform.internal.refusal
import dev.jordond.filmstrip.transform.internal.refusedLowering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.stillUnsupportedMessage
import dev.jordond.filmstrip.webcodecs.internal.interop.BROWSER_CONTAINERS
import dev.jordond.filmstrip.webcodecs.internal.render.MAX_CANVASES

internal class BrowserPlanner(
  resolvers: List<EffectResolver>,
  audioResolvers: List<AudioEffectResolver> = emptyList(),
) {
  private val planner =
    ExportPlanner(
      resolvers = resolvers,
      audioResolvers = audioResolvers,
      renderCapabilities = { _, encodesHdr -> renderCapabilities(encodesHdr) },
      parityOf = ::browserParityOf,
      unclaimedMessage = { specId ->
        "No resolver claimed $specId on the browser backend. Add the artifact that defines it, or a " +
          "resolver that recognises RenderApi.WebGl."
      },
      ladder = BROWSER_LADDER,
      supportsCopy = true,
      canToneMap = true,
      transitionLimit = ::browserTransitionLimit,
      layerLimit = ::layerLimit,
      muxerAccepts = { info -> Mp4Copy.accepts(info, alsoVideo = MEDIABUNNY_VIDEO, alsoAudio = MEDIABUNNY_AUDIO) },
      hdrLadder = listOf(VideoCodec.Vp9),
      containers = BROWSER_CONTAINERS,
    )

  internal fun exportGradeOf(
    composition: Composition,
    ask: Ask,
    opaque: Set<MediaSource>,
  ): ExportGrade {
    unconditionalRefusal(composition, ask.infos)?.let { return ExportGrade.Refused(it.export.refusal()) }
    return when (val grade = planner.exportGradeOf(composition, ask)) {
      is ExportGrade.Refused -> opaqueRefusal(opaque)?.let { ExportGrade.Refused(it.export.refusal()) } ?: grade
      is ExportGrade.Settled -> grade
    }
  }

  internal fun copyPacketWindowOf(
    composition: Composition,
    ask: Ask,
  ): CopyPacketWindow? =
    if (unconditionalRefusal(composition, ask.infos) == null) planner.copyPacketWindowOf(composition, ask) else null

  internal suspend fun withFallbackCopyPackets(
    composition: Composition,
    ask: Ask,
    export: NegotiatedExport,
    read: suspend (CopyPacketWindow) -> CopyPacketRead?,
  ): NegotiatedExport = planner.withFallbackCopyPackets(composition, ask, export, read)

  internal fun lower(
    composition: Composition,
    ask: Ask,
    dropped: Set<EffectId> = emptySet(),
    opaque: Set<MediaSource> = emptySet(),
  ): LoweredExport<BrowserRender> {
    unconditionalRefusal(composition, ask.infos)?.let { return it }

    val export = planner.negotiate(composition, ask, dropped)
    val negotiated =
      export.composition ?: return opaqueRefusal(opaque) ?: LoweredExport(export, null)
    val writesVideo = negotiated.audio != AudioSpec.AudioOnly
    if (writesVideo) canvasRefusal(negotiated)?.let { return it }
    if (writesVideo) clipFrameError(negotiated, browserMaxTextureSide())?.let { return refusedLowering(it) }
    if (writesVideo && negotiated.path == ExportPath.Transcode) {
      transcodeOnlyRefusal(composition, ask.infos)?.let { return it }
      opaqueRefusal(drawnSources(composition) intersect opaque)?.let { return it }
    }
    return LoweredExport(export, browserRenderOf(negotiated, composition))
  }

  private fun unconditionalRefusal(
    composition: Composition,
    infos: Map<MediaSource, MediaInfo>,
  ): LoweredExport<Nothing>? {
    if (composition.tracks.flatMap { it.clips }.any { it.source is MediaSource.Image }) {
      return refusedLowering(FilmstripError.SourceNotExportable(stillUnsupportedMessage("browser")))
    }

    val primary = composition.tracks.firstOrNull() ?: return null
    primary.clips.forEachIndexed { index, clip ->
      val info = infos[clip.source] ?: return@forEachIndexed
      if (index > 0 && info.video == null) {
        val message = "Clip ${clip.source.describe()} has no video track."
        return refusedLowering(FilmstripError.InvalidComposition(CompositionProblem.NoPrimaryVideo, message, 0, index))
      }
    }
    return null
  }

  private fun transcodeOnlyRefusal(
    composition: Composition,
    infos: Map<MediaSource, MediaInfo>,
  ): LoweredExport<Nothing>? {
    val primary = composition.tracks.firstOrNull() ?: return null
    primary.clips.forEachIndexed { index, clip ->
      val info = infos[clip.source] ?: return@forEachIndexed
      if ((info.video?.rotationDegrees ?: 0) != 0) {
        return refusedLowering(
          FilmstripError.InvalidComposition(
            CompositionProblem.BackendLimit,
            "The source ${clip.source.describe()} carries container rotation, and the browser " +
              "pipeline does not bake it yet.",
            trackIndex = 0,
            clipIndex = index,
          ),
        )
      }
    }
    return null
  }

  private fun drawnSources(composition: Composition): Set<MediaSource> =
    composition.tracks
      .firstOrNull()
      ?.clips
      ?.mapTo(mutableSetOf()) { it.source }
      .orEmpty()

  private fun opaqueRefusal(opaque: Set<MediaSource>): LoweredExport<Nothing>? {
    val source = opaque.firstOrNull() ?: return null

    return refusedLowering(
      FilmstripError.SourceNotExportable(
        "The source ${source.describe()} decodes to an opaque frame in this browser, so its " +
          "grade cannot be read to keep it or to tone map it. Leave the clip untouched so its " +
          "packets can be copied across.",
      ),
    )
  }
}

internal val BROWSER_LADDER: List<VideoCodec> = listOf(VideoCodec.H264, VideoCodec.Vp9, VideoCodec.Hevc)

internal fun browserParityOf(specId: EffectId): EffectParity? =
  when (specId) {
    EffectIds.CROP,
    EffectIds.CROP_RECT,
    EffectIds.FLIP,
    EffectIds.ROTATE,
    EffectIds.SCALE,
    EffectIds.KEN_BURNS,
    EffectIds.BRIGHTNESS,
    EffectIds.RGB_ADJUSTMENT,
    EffectIds.CONTRAST,
    EffectIds.SATURATION,
    EffectIds.HUE_ROTATE,
    EffectIds.SEPIA,
    EffectIds.INVERT,
    EffectIds.COLOR_MATRIX,
    EffectIds.GAUSSIAN_BLUR,
    EffectIds.VIGNETTE,
    EffectIds.IMAGE_OVERLAY,
    EffectIds.TEXT_OVERLAY,
    -> EffectParity.Exact
    else -> null
  }

internal fun renderCapabilities(encodesHdr: Boolean): RenderCapabilities =
  RenderCapabilities(
    api = RenderApi.WebGl,
    supportsFragmentShader = true,
    supportsComputeShader = false,
    supportsHdr = encodesHdr,
    colorSpaces = setOf(ColorSpace.Bt709, ColorSpace.Bt601, ColorSpace.Bt2020),
    maxTextureSize = browserMaxTextureSide(),
    features = setOf(RenderFeature.ExternalTexture, RenderFeature.TextRendering, RenderFeature.HdrToneMapping),
  )

private val MEDIABUNNY_VIDEO = setOf(CodecKind.Vp8)
private val MEDIABUNNY_AUDIO = setOf(CodecKind.Vorbis)

private fun canvasRefusal(negotiated: ResolvedComposition): LoweredExport<Nothing>? {
  val (trackIndex, clipIndex, most) =
    negotiated.tracks
      .flatMapIndexed { trackIndex, track ->
        track.clips.mapIndexed { clipIndex, clip -> Triple(trackIndex, clipIndex, clip.placement.canvases.size) }
      }.maxByOrNull { it.third } ?: return null
  if (most <= MAX_CANVASES) return null
  return refusedLowering(
    FilmstripError.InvalidComposition(
      CompositionProblem.BackendLimit,
      "A clip builds $most canvases, and the browser draws at most $MAX_CANVASES. Each letterboxing or stretching " +
        "crop with an effect after it that reads its bars builds one.",
      trackIndex,
      clipIndex,
    ),
  )
}

internal fun clipFrameError(
  negotiated: ResolvedComposition,
  maxSide: Int,
): FilmstripError? {
  val frame =
    negotiated.tracks
      .flatMap { it.clips }
      .filter { it.stagePasses(negotiated.fill).isNotEmpty() }
      .map { it.stageFrameOn(negotiated.output.size) }
      .firstOrNull { maxOf(it.width, it.height) > maxSide }
      ?: return null
  return FilmstripError.UnsupportedResolution(
    frame,
    Size(maxSide, maxSide),
    "A clip's own frame is ${frame.width} by ${frame.height} pixels, past the $maxSide this page's textures reach on " +
      "a side. Its shader passes draw on that whole frame, which a fit that crops makes bigger than the output.",
  )
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun browserTransitionLimit(ask: TransitionAsk): String? =
  when (ask.kind) {
    TransitionKind.Dissolve,
    is TransitionKind.FadeThrough,
    is TransitionKind.Wipe,
    is TransitionKind.Slide,
    is TransitionKind.Push,
    -> null
    else -> error("No browser limit for transition kind ${ask.kind}.")
  }
