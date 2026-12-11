package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.audio.AudioEffectResolver
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.ffmpeg.internal.lowering.CODEC_LADDER
import dev.jordond.filmstrip.ffmpeg.internal.lowering.DecodedFrame
import dev.jordond.filmstrip.ffmpeg.internal.lowering.GraphLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LIVE_PROTOCOL
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LoopedAsk
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LoopedKey
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LoopedSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ReadStill
import dev.jordond.filmstrip.ffmpeg.internal.lowering.STILL_FILTERS
import dev.jordond.filmstrip.ffmpeg.internal.lowering.SdColor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillAsk
import dev.jordond.filmstrip.ffmpeg.internal.lowering.canToneMap
import dev.jordond.filmstrip.ffmpeg.internal.lowering.drawsAuthoredFill
import dev.jordond.filmstrip.ffmpeg.internal.lowering.filterNames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.hdrPixelFormatFor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.lightMixFilterNames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.lightOverFilterNames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.liveFilterNames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.loopedAsks
import dev.jordond.filmstrip.ffmpeg.internal.lowering.noLiveProtocol
import dev.jordond.filmstrip.ffmpeg.internal.lowering.stillAsks
import dev.jordond.filmstrip.ffmpeg.internal.lowering.tooManyLiveInputs
import dev.jordond.filmstrip.ffmpeg.internal.picture.decodingOverlayPictures
import dev.jordond.filmstrip.ffmpeg.internal.probe.SourceStart
import dev.jordond.filmstrip.ffmpeg.internal.process.BytesRoot
import dev.jordond.filmstrip.ffmpeg.internal.process.DEFAULT_BYTES_ROOT
import dev.jordond.filmstrip.ffmpeg.internal.process.READS_FILES
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.carriesMotion
import dev.jordond.filmstrip.ffmpeg.internal.process.readablePath
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.EncoderAsk
import dev.jordond.filmstrip.transform.internal.ExportGrade
import dev.jordond.filmstrip.transform.internal.ExportPlanner
import dev.jordond.filmstrip.transform.internal.LoweredExport
import dev.jordond.filmstrip.transform.internal.NegotiatedExport
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketRead
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketWindow
import dev.jordond.filmstrip.transform.internal.copy.withFallbackCopyPackets
import dev.jordond.filmstrip.transform.internal.geometry.backgroundGain
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.negotiation.ContainerSupport
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.effectsThatRequireSdr
import dev.jordond.filmstrip.transform.internal.refusal
import dev.jordond.filmstrip.transform.internal.refusedLowering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.anyClipExposesFill
import kotlin.time.Duration

internal class FfmpegPlanner(
  private val toolchain: Toolchain,
  resolvers: List<EffectResolver>,
  private val bytesRoot: BytesRoot = DEFAULT_BYTES_ROOT,
  audioResolvers: List<AudioEffectResolver> = emptyList(),
) {
  private val canToneMap = canToneMap(toolchain)

  private val planner =
    ExportPlanner(
      resolvers = decodingOverlayPictures(resolvers, toolchain),
      audioResolvers = audioResolvers,
      renderCapabilities = { outputSize, encodesHdr ->
        renderCapabilities(canToneMap, outputSize, encodesHdr)
      },
      parityOf = FfmpegParity::of,
      unclaimedMessage = { specId ->
        "No resolver claimed $specId on the ffmpeg backend. Add the artifact that defines it, or a " +
          "resolver that recognises RenderApi.FilterGraph."
      },
      ladder = CODEC_LADDER,
      noteOf = FfmpegParity::noteFor,
      supportsCopy = true,
      transitionLimit = ::ffmpegTransitionLimit,
      layerLimit = { null },
      canToneMap = canToneMap,
      containers = FFMPEG_CONTAINERS,
    )

  fun exportGradeOf(
    composition: Composition,
    ask: Ask,
  ): ExportGrade {
    try {
      sourceRefusal(composition)?.let { return ExportGrade.Refused(it.export.refusal()) }
    } catch (failure: MediaBytesFileFailure) {
      return ExportGrade.Refused(FilmstripError.SourceUnreadable(failure.source, failure.message))
    }
    return planner.exportGradeOf(composition, ask)
  }

  fun encoderAskOf(
    composition: Composition,
    ask: Ask,
  ): EncoderAsk? = planner.encoderAskOf(composition, ask)

  fun fallbackEncoderAskOf(
    composition: Composition,
    ask: Ask,
    negotiated: NegotiatedExport,
  ): EncoderAsk? = planner.fallbackEncoderAskOf(composition, ask, negotiated)

  fun opensSources(composition: Composition): Boolean =
    try {
      sourceRefusal(composition) == null
    } catch (_: MediaBytesFileFailure) {
      false
    }

  fun copyPacketWindowOf(
    composition: Composition,
    ask: Ask,
  ): CopyPacketWindow? =
    try {
      if (sourceRefusal(composition) == null) planner.copyPacketWindowOf(composition, ask) else null
    } catch (_: MediaBytesFileFailure) {
      null
    }

  fun loopedAsksOf(
    composition: Composition,
    ask: Ask,
  ): List<LoopedAsk> =
    try {
      if (composition.tracks.none { it.looping } || sourceRefusal(composition) != null) {
        emptyList()
      } else {
        planner
          .negotiate(composition, ask, emptySet())
          .composition
          ?.loopedAsks()
          .orEmpty()
      }
    } catch (_: MediaBytesFileFailure) {
      emptyList()
    }

  suspend fun withFallbackCopyPackets(
    composition: Composition,
    ask: Ask,
    export: NegotiatedExport,
    read: suspend (CopyPacketWindow) -> CopyPacketRead?,
  ): NegotiatedExport = planner.withFallbackCopyPackets(composition, ask, export, read)

  fun stillAsksOf(
    composition: Composition,
    ask: Ask,
  ): List<StillAsk> =
    try {
      if (composition.tracks.none { track -> track.clips.any { it.source is MediaSource.Image } } ||
        sourceRefusal(composition) != null
      ) {
        emptyList()
      } else {
        planner
          .negotiate(composition, ask, emptySet())
          .composition
          ?.stillAsks()
          .orEmpty()
      }
    } catch (_: MediaBytesFileFailure) {
      emptyList()
    }

  fun lower(
    composition: Composition,
    ask: Ask,
    dropped: Set<EffectId> = emptySet(),
    sdColors: Map<MediaSource, SdColor> = emptyMap(),
    bt709Sources: Set<MediaSource> = emptySet(),
    untaggedSources: Set<MediaSource> = emptySet(),
    tailFormatSources: Set<MediaSource> = emptySet(),
    loopedReads: Map<LoopedKey, LoopedSource> = emptyMap(),
    stills: Map<StillAsk, ReadStill> = emptyMap(),
    previewAt: Duration = Duration.ZERO,
    decodes: Map<MediaSource, DecodedFrame> = emptyMap(),
    starts: Map<MediaSource, SourceStart> = emptyMap(),
  ): LoweredExport<Invocation> =
    try {
      lowerReadable(
        composition,
        ask,
        dropped,
        sdColors,
        bt709Sources,
        untaggedSources,
        tailFormatSources,
        loopedReads,
        stills,
        previewAt,
        decodes,
        starts,
      )
    } catch (failure: MediaBytesFileFailure) {
      refusedLowering(FilmstripError.SourceUnreadable(failure.source, failure.message))
    }

  private fun lowerReadable(
    composition: Composition,
    ask: Ask,
    dropped: Set<EffectId>,
    sdColors: Map<MediaSource, SdColor>,
    bt709Sources: Set<MediaSource>,
    untaggedSources: Set<MediaSource>,
    tailFormatSources: Set<MediaSource>,
    loopedReads: Map<LoopedKey, LoopedSource>,
    stills: Map<StillAsk, ReadStill>,
    previewAt: Duration,
    decodes: Map<MediaSource, DecodedFrame>,
    starts: Map<MediaSource, SourceStart>,
  ): LoweredExport<Invocation> {
    sourceRefusal(composition)?.let { return it }

    val export = planner.negotiate(composition, ask, dropped)
    val negotiated = export.composition ?: return LoweredExport(export, null)
    val fill = negotiated.fill
    if (fill is Fill.Blurred && negotiated.anyClipExposesFill) {
      BLUR_FILTERS.firstOrNull { !toolchain.hasFilter(it) }?.let { return unsupportedBlur(it) }
      if (fill.backgroundGain != 1f &&
        !toolchain.hasFilter("colorchannelmixer")
      ) {
        return unsupportedBlur("colorchannelmixer")
      }
    }
    if (!toolchain.carriesMotion() && negotiated.tracks.any { track -> track.clips.any { it.shutter != null } }) {
      return refusedLowering(toolchainLacks(NO_MOTION_CHANNEL))
    }
    val effects =
      negotiated.tracks.flatMap { track -> track.clips.flatMap { it.effects } } + negotiated.compositionEffects
    val drawsOnColor = effects.any { it.stage != EffectStage.Geometry }
    effects.forEach { effect ->
      effect.effect.fragment.filterNames().firstOrNull { !toolchain.hasFilter(it) }?.let { filter ->
        val message = missingFilter(filter, effect.specId.value)
        return refusedLowering(FilmstripError.UnsupportedEffect(effect.specId, message))
      }
    }
    sdColors.values.forEach { color ->
      color.filterNames().firstOrNull { !toolchain.hasFilter(it) }?.let { filter ->
        return refusedLowering(toolchainLacks(missingFilter(filter, SD_CLIP)))
      }
    }
    val mixes = negotiated.audio != AudioSpec.AudioOnly && negotiated.tracks.any { it.clips.any { c -> c.hasEdge } }
    if (mixes) {
      val lightFilters = negotiated.hdrTransfer?.let(::lightMixFilterNames).orEmpty()
      (listOf("blend") + lightFilters).firstOrNull { !toolchain.hasFilter(it) }?.let { filter ->
        return refusedLowering(toolchainLacks(missingFilter(filter, "a transition")))
      }
    }
    if (negotiated.tracks.any { it.layer != null }) {
      val lightFilters = negotiated.hdrTransfer?.let(::lightOverFilterNames).orEmpty()
      (LAYER_FILTERS + lightFilters).firstOrNull { !toolchain.hasFilter(it) }?.let { filter ->
        return refusedLowering(toolchainLacks(missingFilter(filter, "a layer")))
      }
    }
    val laysStill =
      negotiated.tracks.any { track ->
        track.content != TrackContent.Audio && track.clips.any { it.source is MediaSource.Image }
      }
    if (laysStill) {
      STILL_FILTERS.firstOrNull { !toolchain.hasFilter(it) }?.let { filter ->
        return refusedLowering(toolchainLacks(missingFilter(filter, "a still image")))
      }
    }
    val lowering = { readsLivePlanes: Boolean, liveForm: Invocation?, liveFallback: String? ->
      GraphLowering(
        negotiated = negotiated,
        hdrPixelFormat = hdrPixelFormatFor(negotiated.encoderName, negotiated.hdrTransfer),
        bytesRoot = bytesRoot,
        sdColors = sdColors,
        keepsSdColor =
          !drawsOnColor && !negotiated.drawsAuthoredFill && composition.effectsThatRequireSdr().isEmpty(),
        tailFormatSources = tailFormatSources,
        untaggedSources = untaggedSources,
        readsLivePlanes = readsLivePlanes,
        liveForm = liveForm,
        liveFallback = liveFallback,
        copyVideoPackets = negotiated.copyPrefix?.count,
        loopedReads = loopedReads,
        stills = stills,
        previewAt = previewAt,
        decodes = decodes,
        starts = starts,
      ).build()
    }
    val fragments = effects.map { it.effect.fragment }
    if (fragments.none { it.live != null }) return LoweredExport(export, lowering(false, null, null))
    val sources = negotiated.tracks.flatMap { track -> track.clips.map { it.source } }
    val refusal =
      toolchain.liveRefusal(fragments) ?: untaggedFrames(fragments, sources.all { it in bt709Sources })
    val live = if (refusal == null) lowering(true, null, null) else null
    val overCap = live?.let { form -> tooManyLiveInputs(form.inputs.count { it.source is InputSource.Live }) }
    val fallback = refusal ?: overCap
    return LoweredExport(export, lowering(false, live.takeIf { fallback == null }, fallback))
  }

  private fun unreadable(source: MediaSource): LoweredExport<Nothing> =
    refusedLowering(FilmstripError.SourceUnreadable(source.describe(), READS_FILES))

  private fun sourceRefusal(composition: Composition): LoweredExport<Nothing>? {
    composition.tracks.flatMap { it.clips }.forEach { clip ->
      if (clip.source.heldFor != null) return@forEach
      readablePath(clip.source, bytesRoot) ?: return unreadable(clip.source)
    }
    return null
  }

  private fun unsupportedBlur(filter: String): LoweredExport<Nothing> =
    refusedLowering(toolchainLacks(missingBlurFilter(filter)))

  private fun toolchainLacks(message: String): FilmstripError =
    FilmstripError.ToolchainMissing(FFMPEG, toolchain.version.printed, message)
}

private fun untaggedFrames(
  fragments: List<FilterFragment>,
  everySourceBt709: Boolean,
): String? =
  if (!everySourceBt709 && fragments.any { it.live?.needsBt709Frames == true }) {
    "A clip here is not tagged BT.709, and a look's plane with chroma of its own would move on the way onto it, " +
      "so it draws its map with its own graph."
  } else {
    null
  }

private fun Toolchain.liveRefusal(fragments: List<FilterFragment>): String? {
  if (!hasInputProtocol(LIVE_PROTOCOL)) return noLiveProtocol()
  return fragments
    .flatMap { it.liveFilterNames() }
    .firstOrNull { !hasFilter(it) }
    ?.let { "This ffmpeg build has no $it filter, so a look draws its map with its own graph." }
}

private val ResolvedClip.hasEdge: Boolean
  get() = transitionIn != null || transitionOut != null

private val BLUR_FILTERS = listOf("convolution", "pad", "fillborders", "transpose")

private const val FFMPEG = "ffmpeg"

private const val NO_MOTION_CHANNEL =
  "This ffmpeg build has no unix input protocol, or http and ipfs together, so it cannot blur a moving clip. " +
    "Turn the look's motion blur off instead."

private const val SD_CLIP = "a clip on SMPTE C or EBU primaries"

internal fun missingBlurFilter(filter: String): String =
  "This ffmpeg build has no $filter filter, so it cannot lower Fill.Blurred. Use Fill.Solid instead."

internal fun missingFilter(
  filter: String,
  what: String,
): String = "This ffmpeg build has no $filter filter, so it cannot lower $what."

private fun renderCapabilities(
  canToneMap: Boolean,
  outputSize: Size,
  encodesHdr: Boolean,
): RenderCapabilities =
  RenderCapabilities(
    api = RenderApi.FilterGraph,
    supportsFragmentShader = false,
    supportsComputeShader = false,
    supportsHdr = encodesHdr,
    colorSpaces = setOf(ColorSpace.Bt709, ColorSpace.Bt601, ColorSpace.Bt2020),
    maxTextureSize = maxOf(outputSize.width, outputSize.height, MAX_TEXTURE_FLOOR),
    features =
      buildSet {
        add(RenderFeature.MultipassRender)
        add(RenderFeature.TextRendering)
        if (canToneMap) add(RenderFeature.HdrToneMapping)
      },
  )

private const val MAX_TEXTURE_FLOOR = 16_384

private val FFMPEG_CONTAINERS =
  ContainerSupport(
    writes = setOf(Container.Mp4, Container.Mov, Container.WebM),
    copies = setOf(Container.Mp4, Container.Mov, Container.WebM),
  )

@OptIn(ExperimentalFilmstripApi::class)
private val LAYER_FILTERS = listOf("blend", "overlay", "lutyuv", "geq")

internal fun ffmpegTransitionLimit(ask: TransitionAsk): String? =
  when (ask.kind) {
    TransitionKind.Dissolve,
    is TransitionKind.FadeThrough,
    is TransitionKind.Wipe,
    is TransitionKind.Slide,
    is TransitionKind.Push,
    -> null
    else -> error("No ffmpeg limit for transition kind ${ask.kind}.")
  }
