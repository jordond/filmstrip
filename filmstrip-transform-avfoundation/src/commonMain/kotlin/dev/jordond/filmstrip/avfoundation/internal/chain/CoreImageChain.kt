package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.FrameCollector
import dev.jordond.filmstrip.avfoundation.internal.byteCount
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FrameInfo
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.derivesFromFrame
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.showsBlurredFill
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.resolve.drawsSameFormatAs
import dev.jordond.filmstrip.transform.internal.resolve.effectsOverFill
import dev.jordond.filmstrip.transform.internal.resolve.effectsUnderFill
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import platform.AVFoundation.AVAsynchronousCIImageFilteringRequest
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIColor
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.CIVector
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration

@OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)
internal class CoreImageChain(
  resolved: ResolvedComposition,
  spans: List<ClipSpan>,
  encodesHdr: Boolean,
) {
  init {
    check(!(resolved.hasVideoTransition && !resolved.laysVideoOnGrid)) { UNDRAWN_TRANSITION }
  }

  private val latch = AtomicReference(Latched(ChainSnapshot(resolved, spans, encodesHdr), failure = null))

  private val snapshot: ChainSnapshot get() = latch.load().snapshot

  public val output: OutputFormat get() = snapshot.output

  public val transfer: HdrTransfer? get() = snapshot.transfer

  public val encodesHdr: Boolean get() = snapshot.encodesHdr

  internal val spans: List<ClipSpan> get() = snapshot.spans

  private val context: CIContext? = renderingContext()

  internal val renderer: CIContext? get() = context

  private val stills = CoreImageStills()

  public val failure: FilmstripError? get() = latch.load().failure

  @Volatile
  public var onFailure: ((FilmstripError) -> Unit)? = null

  public fun updateParameters(resolved: ResolvedComposition) {
    val current = snapshot
    val refusal = swapRefusalOf(resolved, current)
    require(refusal == null) { refusal.orEmpty() }

    latch.store(Latched(ChainSnapshot(resolved, current.spans.respannedOnto(resolved), current.encodesHdr), null))
  }

  public fun takesParametersOf(resolved: ResolvedComposition): Boolean = swapRefusalOf(resolved, snapshot) == null

  private fun swapRefusalOf(
    resolved: ResolvedComposition,
    current: ChainSnapshot,
  ): String? =
    when {
      !current.resolved.drawsSameFormatAs(resolved) -> {
        "A swap cannot change the format it draws. It was ${current.resolved.drawnFormat}, and " +
          "${resolved.drawnFormat} was given."
      }
      resolved.pictureClipLayouts != current.resolved.pictureClipLayouts -> {
        "A swap keeps the clips, layers and transitions it already lays, so it cannot move a span, add or drop a " +
          "layer or change a transition."
      }
      resolved.pictureClipDurations != current.resolved.pictureClipDurations -> {
        "A swap keeps the spans it already has, so it cannot change the timeline they cover. It was " +
          "${current.resolved.pictureClipDurations}, and ${resolved.pictureClipDurations} was given."
      }
      resolved.pictureClipBlurs != current.resolved.pictureClipBlurs -> {
        "A swap keeps the video tracks it already has, and a clip blurred along its motion lays one more than a " +
          "sharp one."
      }
      !current.resolved.laysSameFramesAs(resolved) -> {
        "A swap keeps the video track it already has, and a copy of this clip lays a frame a transcode leaves out."
      }
      else -> {
        null
      }
    }

  private val ResolvedComposition.drawnFormat: String
    get() = "${output.size} at ${output.frameRate}, $hdr, transfer $hdrTransfer, audio ${output.audioCodec}"

  @OptIn(BetaInteropApi::class)
  public fun render(request: AVAsynchronousCIImageFilteringRequest) {
    autoreleasepool {
      val state = snapshot
      val source = request.sourceFrame()
      request.finish(drawn(state, source, request.compositionTime.toDuration()), context)
      FrameCollector.Shared.drew(source.byteCount() + state.output.size.byteCount())
    }
  }

  internal val current: ChainSnapshot get() = snapshot

  internal fun drawn(
    state: ChainSnapshot,
    source: CIImage,
    time: Duration,
  ): CIImage = drawn(state, time) { span -> span?.let { source.rotated(it.rotationDegrees) } ?: source }

  internal fun drawn(
    state: ChainSnapshot,
    time: Duration,
    sourceOf: (ClipSpan?) -> CIImage,
  ): CIImage =
    try {
      compose(state, time, sourceOf)
    } catch (broken: SourceFrameMismatch) {
      throw broken
    } catch (broken: StepFailure) {
      failed(state, FilmstripError.UnsupportedEffect(broken.specId, broken.reason))
      sourceOf(state.spansAt(time).firstOrNull())
    } catch (broken: Exception) {
      failed(state, FilmstripError.Underlying(null, broken.failureDetail()))
      sourceOf(state.spansAt(time).firstOrNull())
    }

  private fun failed(
    state: ChainSnapshot,
    error: FilmstripError,
  ) {
    while (true) {
      val held = latch.load()
      if (held.snapshot !== state || held.failure != null) return
      if (latch.compareAndSet(held, Latched(state, error))) break
    }
    onFailure?.invoke(error)
  }

  private class Latched(
    val snapshot: ChainSnapshot,
    val failure: FilmstripError?,
  )

  private fun compose(
    state: ChainSnapshot,
    time: Duration,
    sourceOf: (ClipSpan?) -> CIImage,
  ): CIImage {
    val frameRate = state.output.frameRate
    val nearest = outputSlotOf(time, frameRate)
    val pair = state.dissolvingAt(time)
    if (pair == null) {
      val owner = state.ownerAt(time)
      val slot = owner?.let { nearest.coerceInto(it.slotsAt(frameRate)) } ?: nearest
      val drawnAt = owner?.heldFrom?.let { minOf(time, it) } ?: time
      val frame = FrameInfo(state.compositionAttributes, drawnAt)
      return sideOf(state, owner, sourceOf(owner), time)
        .finished(state, listOfNotNull(owner), slot, frame, time, sourceOf)
    }

    val (outgoing, incoming) = pair
    val edge = checkNotNull(incoming.transitionIn)
    val slot = nearest.coerceInto(edge.slots)
    val progress = transitionProgressAt(slot, edge.slots, edge.easing)
    val frame = FrameInfo(state.compositionAttributes, time)
    val to = sideOf(state, incoming, sourceOf(incoming), time)
    if (progress >= 1.0) return to.finished(state, listOf(outgoing, incoming), slot, frame, time, sourceOf)
    val from = sideOf(state, outgoing, sourceOf(outgoing), time)
    val mixed = from.mixedInto(to, edge, progress, state.output.size, state.encodedTransfer)
    return mixed.finished(state, listOf(outgoing, incoming), slot, frame, time, sourceOf)
  }

  private fun sideOf(
    state: ChainSnapshot,
    span: ClipSpan?,
    source: CIImage,
    time: Duration,
  ): CIImage {
    val resolved = state.resolved
    val size = state.output.size
    var image = source

    val drawnAt = span?.heldFrom?.let { minOf(time, it) } ?: time

    if (span != null) {
      image = picture(state, span, image).throughChain(span, FrameInfo(span.attributes, drawnAt), resolved.fill)
    } else {
      image = image.cleared()
    }

    val fill = if (span == null && resolved.fill is Fill.Blurred) Fill.Black else resolved.fill
    val rect = span?.drawnRect ?: NormalizedRect.Full
    val frame = FrameInfo(state.compositionAttributes, drawnAt)

    val blendsInCodes = span?.hasAlpha == true && state.encodedTransfer == null

    if (fill.derivesFromFrame) {
      val hidden = span != null && !span.hasAlpha && !span.placement.showsBlurredFill(size)
      val under = if (hidden) Fill.Black else fill
      return image
        .fittedTo(
          size,
          rect,
          under,
          state.encodedTransfer,
          state.compositionAttributes.colorSpace,
          inCodes = blendsInCodes,
        ).stepped(resolved.effectsUnderFill, frame)
    }

    val laid = image.laidAt(size, rect)
    val graded =
      laid.stepped(
        resolved.effectsUnderFill,
        frame,
        layout = CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble()),
      )
    val background = image.fillImage(fill, size, state.encodedTransfer, state.compositionAttributes.colorSpace)
    return graded.over(background, mask = laid, size = size, inCodes = blendsInCodes)
  }

  private fun picture(
    state: ChainSnapshot,
    span: ClipSpan,
    source: CIImage,
  ): CIImage {
    val still = span.still ?: return source
    return stills.of(still, span.attributes.inputSize, state.encodedTransfer, state.compositionAttributes.colorSpace)
  }

  private fun CIImage.finished(
    state: ChainSnapshot,
    spans: List<ClipSpan>,
    slot: Long,
    frame: FrameInfo,
    time: Duration,
    sourceOf: (ClipSpan?) -> CIImage,
  ): CIImage =
    state
      .layersAt(time)
      .groupBy { it.track }
      .values
      .fold(fadedAt(state, spans, slot)) { running, group -> running.withLayer(state, group, sourceOf, time) }
      .stepped(state.resolved.effectsOverFill, frame)

  private fun CIImage.withLayer(
    state: ChainSnapshot,
    group: List<ClipSpan>,
    sourceOf: (ClipSpan?) -> CIImage,
    time: Duration,
  ): CIImage {
    val layer = checkNotNull(group.first().layer)
    val size = state.output.size
    val scissor = layer.pixelRectIn(size)
    val slot = outputSlotOf(time, state.output.frameRate)
    val pair = group.dissolvingPair()
    var image =
      if (pair == null) {
        group.map { layerSide(state, it, sourceOf(it), time) }.reduce { under, over ->
          over.imageByCompositingOverImage(under)
        }
      } else {
        val (outgoing, incoming) = pair
        val edge = checkNotNull(incoming.transitionIn)
        val progress = transitionProgressAt(slot.coerceInto(edge.slots), edge.slots, edge.easing)
        val to = layerSide(state, incoming, sourceOf(incoming), time)
        if (progress >= 1.0) {
          to
        } else {
          layerSide(state, outgoing, sourceOf(outgoing), time).mixedInRect(to, edge, progress, scissor, state)
        }
      }
    group.firstNotNullOfOrNull { span -> span.colourEdgeAt(slot)?.let { span to it } }?.let { (span, edge) ->
      image = image.throughColour(span, edge, slot, scissor, state)
    }
    var weight = layerWeightOf(layer.opacity)
    group.firstNotNullOfOrNull { span -> span.beneathEdgeAt(slot)?.let { span to it } }?.let { (span, edge) ->
      val progress = transitionProgressAt(slot, edge.slots, edge.easing)
      val sense = if (edge === span.transitionIn) LayerEdgeSense.In else LayerEdgeSense.Out
      if (edge.kind == TransitionKind.Dissolve) {
        weight = layerEdgeWeightOf(layer.opacity.toDouble(), edge.kind, sense, progress)
      } else {
        image = image.cutToEdge(edge.kind, sense, progress, scissor, size)
      }
    }
    val transfer = state.encodedTransfer
    if (transfer != null) return layeredInLight(image, weight, scissor.inCoreImage(size), transfer)
    return blendedInCodes(image) { over ->
      over
        .imageByApplyingFilter("CIColorMatrix", mapOf("inputAVector" to CIVector.vectorWithX(0.0, 0.0, 0.0, weight)))
        .imageByCompositingOverImage(this)
    }
  }

  private fun layerSide(
    state: ChainSnapshot,
    span: ClipSpan,
    source: CIImage,
    time: Duration,
  ): CIImage {
    val layer = checkNotNull(span.layer)
    val size = state.output.size
    val image = picture(state, span, source).throughChain(span, FrameInfo(span.attributes, time), Fill.Black)
    val drawn = span.drawnRect.inWholePixelsOf(size).normalizedIn(size)
    val laid = image.laidAt(size, drawn).imageByCroppingToRect(layer.pixelRectIn(size).inCoreImage(size))
    return laid.stepped(
      state.resolved.effectsUnderFill,
      FrameInfo(state.compositionAttributes, time),
      layout = CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble()),
    )
  }

  private fun CIImage.throughColour(
    span: ClipSpan,
    edge: ResolvedTransition,
    slot: Long,
    scissor: PixelRect,
    state: ChainSnapshot,
  ): CIImage {
    val colour = (edge.partner as TransitionPartner.Colour).color
    val target =
      CIImage(color = fillCIColor(colour, state.encodedTransfer))
        .imageByCroppingToRect(scissor.inCoreImage(state.output.size))
    val progress = transitionProgressAt(slot, edge.slots, edge.easing)
    return if (edge === span.transitionIn) {
      target.mixedInRect(this, edge, progress, scissor, state)
    } else {
      mixedInRect(target, edge, progress, scissor, state)
    }
  }

  private fun CIImage.fadedAt(
    state: ChainSnapshot,
    spans: List<ClipSpan>,
    slot: Long,
  ): CIImage {
    spans.forEach { span ->
      val edge = span.colourEdgeAt(slot) ?: return@forEach
      val colour = (edge.partner as TransitionPartner.Colour).color
      val size = state.output.size
      val target =
        CIImage(color = fillCIColor(colour, state.encodedTransfer))
          .imageByCroppingToRect(CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble()))
      val progress = transitionProgressAt(slot, edge.slots, edge.easing)
      val entering = edge === span.transitionIn
      val transfer = state.encodedTransfer
      return if (entering) {
        target.mixedInto(this, edge, progress, size, transfer)
      } else {
        mixedInto(target, edge, progress, size, transfer)
      }
    }
    return this
  }

  private fun CIImage.throughChain(
    span: ClipSpan,
    frame: FrameInfo,
    fill: Fill,
  ): CIImage {
    var image = this
    span.effects.forEachIndexed { index, resolved ->
      image = image.stepped(listOf(resolved), frame.measuring(image, span.attributes))
      val canvas = span.canvasEffectIndices.indexOf(index)
      if (canvas >= 0) image = image.inCanvas(span.placement.canvases[canvas], CIColor.clearColor)
    }
    return if (fill.derivesFromFrame && span.canvasEffectIndices.isNotEmpty()) image.withBlackBars() else image
  }

  private fun CIImage.stepped(
    effects: List<ResolvedEffect>,
    frame: FrameInfo,
    layout: CValue<CGRect>? = null,
  ): CIImage {
    var image = this
    effects.forEach { resolved ->
      val input = image
      val handed =
        if (layout != null && resolved.stage == EffectStage.Spatial) {
          input.imageByCompositingOverImage(CIImage(color = CIColor.clearColor).imageByCroppingToRect(layout))
        } else {
          input
        }
      image =
        try {
          resolved.effect.step.apply(handed, frame)
        } catch (broken: Exception) {
          throw StepFailure(resolved.specId, broken.failureDetail())
        }
      if (resolved.stage in CROPPED_STAGES) image = image.imageByCroppingToRect(input.extent)
    }
    return image
  }

  private companion object {
    val CROPPED_STAGES = setOf(EffectStage.Spatial, EffectStage.Composite)

    fun renderingContext(): CIContext? =
      try {
        CIContext()
      } catch (absent: NullPointerException) {
        null
      }
  }
}

private fun ClipSpan.colourEdgeAt(slot: Long): ResolvedTransition? =
  listOfNotNull(transitionIn, transitionOut).firstOrNull { slot in it.slots && it.partner is TransitionPartner.Colour }

@OptIn(ExperimentalForeignApi::class, ExperimentalFilmstripApi::class)
internal fun CIImage.mixedInto(
  later: CIImage,
  edge: ResolvedTransition,
  progress: Double,
  size: Size,
  transfer: HdrTransfer?,
): CIImage =
  when (val kind = edge.kind) {
    TransitionKind.Dissolve, is TransitionKind.FadeThrough -> {
      if (transfer == null) dissolvedInCodes(later, progress) else dissolvedInLight(later, progress, transfer)
    }
    is TransitionKind.Wipe -> {
      wipedInto(later, kind.from, wipeEdgePx(progress, kind.from.extentIn(size)), size)
    }
    is TransitionKind.Slide -> {
      slidInto(later, kind.from, slideOffsetPx(progress, kind.from.extentIn(size)), size)
    }
    is TransitionKind.Push -> {
      pushedInto(later, kind.from, slideOffsetPx(progress, kind.from.extentIn(size)), size)
    }
    else -> {
      error("No Core Image mix for transition kind $kind.")
    }
  }

private fun ChainSnapshot.dissolvingAt(time: Duration): Pair<ClipSpan, ClipSpan>? = spansAt(time).dissolvingPair()

private fun List<ClipSpan>.dissolvingPair(): Pair<ClipSpan, ClipSpan>? {
  val covering = this
  covering.forEach { incoming ->
    val edge = incoming.transitionIn?.takeIf { it.partner is TransitionPartner.Clip } ?: return@forEach
    val outgoing = covering.firstOrNull { it !== incoming && it.transitionOut.mixesClipOver(edge.slots) }
    if (outgoing != null) return outgoing to incoming
  }
  return null
}

private fun ResolvedTransition?.mixesClipOver(slots: LongRange): Boolean =
  this != null && partner is TransitionPartner.Clip && this.slots == slots

private fun ClipSpan.slotsAt(frameRate: FrameRate): LongRange = outputSlotsOf(TimeRange.of(start, end), frameRate)

private fun Long.coerceInto(slots: LongRange): Long = if (slots.isEmpty()) this else coerceIn(slots)

private const val UNDRAWN_TRANSITION =
  "A transition is mixed on a plan this backend transcodes, so a copy of the clips has no frame to draw it on."

private class StepFailure(
  val specId: EffectId,
  val reason: String,
) : Exception(reason)

internal class SourceFrameMismatch(
  message: String,
) : IllegalStateException(message)
