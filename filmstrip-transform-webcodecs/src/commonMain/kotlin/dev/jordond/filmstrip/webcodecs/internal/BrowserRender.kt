package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.WebGlOverlay
import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effects.color.ColorMatrix
import dev.jordond.filmstrip.effects.color.colorMatrixOfColumnMajor4x4OrNull
import dev.jordond.filmstrip.effects.color.then
import dev.jordond.filmstrip.effects.color.toColumnMajor4x4
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.transform.internal.earliestReadTime
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.coverScale
import dev.jordond.filmstrip.transform.internal.geometry.showsBlurredFill
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.negotiation.hasPicture
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedAudioEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.drawnRect
import dev.jordond.filmstrip.transform.internal.resolve.effectsOverFill
import dev.jordond.filmstrip.transform.internal.resolve.effectsUnderFill
import dev.jordond.filmstrip.transform.internal.resolve.layerSlotsOf
import dev.jordond.filmstrip.transform.internal.videoSlots
import dev.jordond.filmstrip.webcodecs.internal.audio.BrowserAudioMix
import dev.jordond.filmstrip.webcodecs.internal.interop.muxCodecKey
import dev.jordond.filmstrip.webcodecs.internal.interop.webCodecString
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal class BrowserRender(
  val writesVideo: Boolean,
  val clips: List<RenderedClip>,
  val duration: Duration,
  val frameRate: FrameRate,
  val width: Int,
  val height: Int,
  val videoEncoding: VideoEncoding?,
  val container: Container,
  val audioCodec: AudioCodec,
  val bitrate: Int,
  val keyFrameSpacing: Int,
  val leadFrames: Long,
  val estimatedFrames: Long,
  val adjustments: List<Adjustment>,
  val audioFormat: AudioFormat?,
  val audioBitrate: Int?,
  val audioTracks: List<ResolvedTrack>,
  val fill: Fill,
  val hdrTransfer: HdrTransfer?,
  val compositionOverlays: List<WebGlOverlay>,
  val compositionPasses: List<WebGlPass> = emptyList(),
  val compositionPassesOverOverlays: List<WebGlPass> = emptyList(),
  val copyVideoPackets: Int? = null,
  val mixAudioEffects: List<ResolvedAudioEffect> = emptyList(),
  val layers: List<RenderedLayer> = emptyList(),
  val textureSide: Int = browserMaxTextureSide(),
) {
  val stepUs: Double = MICROS_PER_SECOND / frameRate.toDouble()

  fun slotUs(slot: Long): Double = outputSlotTime(slot, frameRate).toDouble(DurationUnit.MICROSECONDS)

  fun readsPlanes(clip: RenderedClip): Boolean = hdrTransfer != null || clip.toneMapFrom != null
}

internal fun browserRenderOf(
  plan: ResolvedComposition,
  composition: Composition,
  textureSide: Int = browserMaxTextureSide(),
): BrowserRender {
  if (plan.audio == AudioSpec.AudioOnly) return audioOnlyRender(plan)

  val track = composition.tracks.first()
  val outputSize = plan.output.size
  val videoCodec = plan.output.videoCodec
  val encodes = plan.path == ExportPath.Transcode
  val frameRate = plan.output.frameRate

  val primary = plan.tracks.first()
  val leadFrames = outputSlotOf(primary.start, frameRate)
  val slots = primary.clips.map { outputSlotsOf(it.span, frameRate) }
  val holder = slots.indexOfLast { !it.isEmpty() }
  val heldFrames = plan.heldTail.size
  val compositionChain = plan.effectsUnderFill
  compositionChain.requireDrawable()
  plan.effectsOverFill.requireDrawable()
  val clips =
    primary.clips.mapIndexed { index, resolved ->
      renderedClip(
        resolved = resolved,
        track = track,
        outputSize = outputSize,
        compositionChain = compositionChain,
        slots = slots[index],
        heldFrames = if (index == holder) heldFrames else 0L,
        toneMaps = plan.hdr == ResolvedHdr.ToneMap,
        fill = plan.fill,
        frameRate = frameRate,
      )
    }

  return BrowserRender(
    writesVideo = true,
    clips = clips,
    duration = plan.duration,
    frameRate = frameRate,
    width = outputSize.width,
    height = outputSize.height,
    videoEncoding =
      if (encodes) {
        VideoEncoding(
          encoderCodec = webCodecString(videoCodec, outputSize, plan.hdrTransfer != null, frameRate),
          muxCodec = muxCodecKey(videoCodec),
        )
      } else {
        null
      },
    container = plan.output.container,
    audioCodec = plan.output.audioCodec,
    bitrate =
      if (encodes) {
        checkNotNull(plan.output.bitrate) { "The planner settles a bitrate on every transcode." }
          .bitsPerSecond
          .coerceAtMost(Int.MAX_VALUE.toLong())
          .toInt()
      } else {
        0
      },
    keyFrameSpacing =
      if (encodes) {
        checkNotNull(
          plan.output.keyFrameSpacing,
        ) { "The planner settles key frames on every transcode." }
      } else {
        0
      },
    leadFrames = leadFrames,
    estimatedFrames = plan.videoSlots,
    adjustments = plan.adjustments,
    audioFormat = plan.output.audioFormat,
    audioBitrate = plan.output.audioBitrateAsInt(),
    audioTracks = plan.tracks,
    mixAudioEffects = plan.mixAudioEffects,
    fill = plan.fill,
    hdrTransfer = plan.hdrTransfer,
    compositionOverlays = plan.effectsOverFill.mapNotNull { it.effect.overlay },
    compositionPasses = plan.effectsOverFill.beneathOverlays().shaderPasses(),
    compositionPassesOverOverlays = plan.effectsOverFill.overOverlays().shaderPasses(),
    copyVideoPackets = plan.copyPrefix?.count,
    layers = layersOf(plan, composition, compositionChain),
    textureSide = textureSide,
  )
}

internal class RenderedLayer(
  val clips: List<RenderedClip>,
  val slots: List<LongRange>,
  val scissor: PixelRect,
  val weight: Float,
  val trackIndexes: List<Int> = clips.indices.toList(),
) {
  val draws: Boolean get() = weight > 0f

  fun clipAt(slot: Long): RenderedClip? {
    if (slots.none { slot in it }) return null
    return clips.lastOrNull { slot >= it.firstSlot && slot < it.firstSlot + it.frames }
  }

  fun clipOfTrackIndex(index: Int): RenderedClip? = trackIndexes.indexOf(index).takeIf { it >= 0 }?.let(clips::get)
}

private fun layersOf(
  plan: ResolvedComposition,
  composition: Composition,
  compositionChain: List<ResolvedEffect>,
): List<RenderedLayer> =
  plan.tracks.withIndex().mapNotNull { (index, resolved) ->
    val layer = resolved.layer ?: return@mapNotNull null
    val frameRate = plan.output.frameRate
    val slots = resolved.layerSlotsOf(frameRate)
    val weight = layerWeightOf(layer.opacity)
    if (slots.isEmpty()) return@mapNotNull null
    val drawn = resolved.clips.withIndex().filter { (_, clip) -> clip.source.hasPicture(clip.info) }
    RenderedLayer(
      trackIndexes = drawn.map { it.index },
      clips =
        drawn
          .map { it.value }
          .map { clip ->
            renderedClip(
              resolved = clip,
              track = composition.tracks[index],
              outputSize = plan.output.size,
              compositionChain = compositionChain,
              slots = outputSlotsOf(clip.span, frameRate),
              heldFrames = 0L,
              toneMaps = plan.hdr == ResolvedHdr.ToneMap,
              fill = plan.fill,
              frameRate = frameRate,
              layer = true,
            )
          },
      slots = slots,
      scissor = layer.pixelRectIn(plan.output.size),
      weight = weight.toFloat(),
    )
  }

private fun renderedClip(
  resolved: ResolvedClip,
  track: Track,
  outputSize: Size,
  compositionChain: List<ResolvedEffect>,
  slots: LongRange,
  heldFrames: Long,
  toneMaps: Boolean,
  fill: Fill,
  frameRate: FrameRate,
  layer: Boolean = false,
): RenderedClip {
  resolved.effects.requireDrawable()
  val raw = track.clips[resolved.sourceIndex]
  val drawn = resolved.drawnRect
  val leaves = resolved.placement.drawnSize
  val cover = coverScale(leaves, outputSize)
  val framing = if (layer) emptyList() else compositionChain
  val lastOverlay = resolved.effects.indexOfLast { it.effect.overlay != null }
  val overOverlays = resolved.effects.overOverlays()
  val clipOverlays = resolved.effects.mapNotNull { it.effect.overlay }
  val overlaysInStage = overOverlays.shaderPasses().isNotEmpty() || (layer && clipOverlays.isNotEmpty())
  val barFill = if (layer) Fill.Black else fill
  val canvasCuts =
    resolved.placement.canvases.mapIndexed { index, canvas ->
      CanvasCut.of(resolved.canvasEffectIndices[index], canvas, barFill)
    }
  val direct = levelsOf((resolved.effects + framing).map { it.effect.pass }, canvasCuts)
  val directLevels = if (layer) direct.levels.map { it.withClearBars() } else direct.levels
  val staged = levelsOf(resolved.effects.map { it.effect.pass }, canvasCuts)
  val final = levelsOf(framing.map { it.effect.pass }, emptyList())
  val clipGrade = resolved.effects.colorMatrix()
  val identity = ColorMatrix.Identity.toColumnMajor4x4()
  val passes = resolved.stagePasses(barFill)
  val beneath =
    if (overlaysInStage) {
      resolved.effects
        .beneathOverlays()
        .shaderPasses()
        .size
    } else {
      passes.size
    }
  val stageFrame = resolved.stageFrameOn(outputSize)
  val passStage =
    if (passes.isEmpty() && !overlaysInStage) {
      null
    } else {
      ClipPassStage(
        matrix = staged.vertex,
        colorMatrix = clipGrade,
        levels = staged.levels.map { it.withClearBars() },
        cornersTested = staged.cornersTested,
        width = stageFrame.width,
        height = stageFrame.height,
        passes = passes.take(beneath),
        overlays = if (overlaysInStage) clipOverlays else emptyList(),
        overlayMatrix = overOverlays.textureMatrix(),
        passesOverOverlays = passes.drop(beneath),
      )
    }
  return RenderedClip(
    source = resolved.source,
    trimStart = resolved.start,
    trimEndUs =
      if (raw.trim?.endExclusive == null && resolved.end >= resolved.info.duration) {
        OPEN_END
      } else {
        resolved.end.microseconds()
      },
    firstSlot = slots.first,
    quadHalfW = drawn.width,
    quadHalfH = drawn.height,
    coverHalfW = leaves.width * cover / outputSize.width,
    coverHalfH = leaves.height * cover / outputSize.height,
    hasBars =
      !layer && (resolved.placement.showsBlurredFill(outputSize) || resolved.info.video?.hasAlpha == true),
    matrix = if (passStage == null) direct.vertex else final.vertex,
    levels = if (passStage == null) directLevels else final.levels,
    cornersTested = if (passStage == null) direct.cornersTested else final.cornersTested,
    overlayMatrix = (resolved.effects.drop(lastOverlay + 1) + framing).textureMatrix(),
    colorMatrix = if (passStage == null) clipGrade else identity,
    compositionColorMatrix = compositionChain.colorMatrix(),
    frames = slots.size,
    heldFrames = heldFrames,
    overlays = if (overlaysInStage) emptyList() else clipOverlays,
    toneMapFrom = if (toneMaps) resolved.info.video?.hdrTransfer else null,
    passStage = passStage,
    passesUnderFill = compositionChain.shaderPasses(),
    speed = resolved.speed,
    frameRate = frameRate,
    transitionIn = resolved.transitionIn,
    transitionOut = resolved.transitionOut,
    spanStart = resolved.span.start,
    audioTrack = resolved.audioTrack,
    runStart = resolved.runStart,
    readStartUs = resolved.earliestReadTime(frameRate).microseconds(),
    quadOffsetX = if (layer) drawn.left + drawn.right - 1f else 0f,
    quadOffsetY = if (layer) 1f - drawn.top - drawn.bottom else 0f,
    orientation =
      resolved.info.video
        ?.takeUnless {
          resolved.source is MediaSource.Image
        }?.let { PictureOrientation.of(it.rotationDegrees, it.mirrored) }
        ?: PictureOrientation.Normal,
    shutter = resolved.shutter,
    hasAlpha = resolved.info.video?.hasAlpha == true,
  )
}

private fun audioOnlyRender(plan: ResolvedComposition): BrowserRender =
  BrowserRender(
    writesVideo = false,
    clips = emptyList(),
    duration = plan.duration,
    frameRate = plan.output.frameRate,
    width = 0,
    height = 0,
    videoEncoding = null,
    container = plan.output.container,
    audioCodec = plan.output.audioCodec,
    bitrate = 0,
    keyFrameSpacing = 0,
    leadFrames = 0,
    estimatedFrames = 0,
    adjustments = plan.adjustments,
    audioFormat = plan.output.audioFormat,
    audioBitrate = plan.output.audioBitrateAsInt(),
    audioTracks = plan.tracks,
    mixAudioEffects = plan.mixAudioEffects,
    fill = plan.fill,
    hdrTransfer = null,
    compositionOverlays = emptyList(),
  )

private fun OutputFormat.audioBitrateAsInt(): Int? = audioBitrate?.bitsPerSecond?.toInt()

private fun List<ResolvedEffect>.textureMatrix(): TextureMatrix = TextureMatrix.of(map { it.effect.pass })

internal fun ResolvedClip.stagePasses(fill: Fill): List<WebGlPass> {
  val shaderPasses = effects.shaderPasses()
  if (fill !is Fill.Blurred || placement.canvases.isEmpty()) return shaderPasses
  val grades = !effects.colorMatrix().contentEquals(ColorMatrix.Identity.toColumnMajor4x4())
  return if (shaderPasses.isEmpty() && !grades) shaderPasses else shaderPasses + BARS_OVER_BLACK
}

internal fun ResolvedClip.stageFrameOn(outputSize: Size): Size =
  Size(
    (drawnRect.width * outputSize.width).roundToInt().coerceAtLeast(1),
    (drawnRect.height * outputSize.height).roundToInt().coerceAtLeast(1),
  )

private fun List<ResolvedEffect>.beneathOverlays(): List<ResolvedEffect> = take(size - overOverlays().size)

private fun List<ResolvedEffect>.overOverlays(): List<ResolvedEffect> {
  val last = indexOfLast { it.effect.overlay != null }
  return if (last < 0) emptyList() else drop(last + 1)
}

private fun List<ResolvedEffect>.shaderPasses(): List<WebGlPass> =
  map {
    it.effect.pass
  }.filter { it.steps.isNotEmpty() }

private fun List<ResolvedEffect>.requireDrawable() {
  for (resolved in this) {
    val pass = resolved.effect.pass
    when {
      resolved.effect.overlay != null -> {
        Unit
      }
      pass.steps.isNotEmpty() -> {
        if (resolved.stage != EffectStage.Spatial && resolved.stage != EffectStage.Composite) {
          throw BrowserExportFailure(
            "Effect ${resolved.specId} draws through its own shader at the ${resolved.stage} stage, and the browser " +
              "runs a shader pass at the Spatial and Composite stages only.",
          )
        }
      }
      pass.textureMatrixAt == null && pass.uniforms.keys.none { it in FOLDED_UNIFORMS } -> {
        throw BrowserExportFailure(
          "Effect ${resolved.specId} resolved to program ${pass.programKey}, which has no fragment source and no " +
            "program the compositor knows, so it would draw nothing.",
        )
      }
    }
  }
}

private fun List<ResolvedEffect>.colorMatrix(): FloatArray =
  fold(ColorMatrix.Identity) { combined, resolved ->
    val columns = resolved.effect.pass.uniforms[COLOR_MATRIX_UNIFORM] ?: return@fold combined
    colorMatrixOfColumnMajor4x4OrNull(columns)?.let { combined.then(it) } ?: combined
  }.toColumnMajor4x4()

private val OPEN_END = Double.POSITIVE_INFINITY

private val LongRange.size: Long get() = if (isEmpty()) 0 else last - first + 1

internal fun Duration.microseconds(): Double = toDouble(DurationUnit.MICROSECONDS)

internal const val TEX_MATRIX_UNIFORM = "uTexMatrix"
private const val COLOR_MATRIX_UNIFORM = "uColorMatrix"
private val FOLDED_UNIFORMS = setOf(TEX_MATRIX_UNIFORM, COLOR_MATRIX_UNIFORM)
