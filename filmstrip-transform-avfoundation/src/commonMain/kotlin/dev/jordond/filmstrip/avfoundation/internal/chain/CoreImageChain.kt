package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FrameInfo
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.geometry.derivesFromFrame
import dev.jordond.filmstrip.transform.internal.geometry.showsBlurredFill
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.resolve.drawsSameFormatAs
import dev.jordond.filmstrip.transform.internal.resolve.effectsOverFill
import dev.jordond.filmstrip.transform.internal.resolve.effectsUnderFill
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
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
    check(!(resolved.hasVideoTransition && (encodesHdr || !resolved.laysVideoOnGrid))) { UNDRAWN_TRANSITION }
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
      resolved.videoClipLayouts != current.resolved.videoClipLayouts -> {
        "A swap keeps the clips and transitions it already lays, so it cannot move a span or change a transition."
      }
      resolved.videoClipDurations != current.resolved.videoClipDurations -> {
        "A swap keeps the spans it already has, so it cannot change the timeline they cover. It was " +
          "${current.resolved.videoClipDurations}, and ${resolved.videoClipDurations} was given."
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
      request.finish(drawn(state, request.sourceFrame(), request.compositionTime.toDuration()), context)
    }
  }

  internal val current: ChainSnapshot get() = snapshot

  internal fun drawn(
    state: ChainSnapshot,
    source: CIImage,
    time: Duration,
  ): CIImage =
    try {
      compose(state, source, time)
    } catch (broken: StepFailure) {
      failed(state, FilmstripError.UnsupportedEffect(broken.specId, broken.reason))
      source
    } catch (broken: Exception) {
      failed(state, FilmstripError.Underlying(null, broken.failureDetail()))
      source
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
    source: CIImage,
    time: Duration,
  ): CIImage {
    val resolved = state.resolved
    val size = state.output.size

    val span = state.spans.firstOrNull { it.covers(time) }
    var image = source

    val drawnAt = span?.heldFrom?.let { minOf(time, it) } ?: time

    if (span != null) {
      span.still?.let { image = stills.of(it, span.attributes.inputSize, state.encodedTransfer) }
      image = image.rotated(span.rotationDegrees)
      image = image.throughChain(span, FrameInfo(span.attributes, drawnAt), resolved.fill)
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
      image =
        image.fittedTo(
          size,
          rect,
          under,
          state.encodedTransfer,
          state.compositionAttributes.colorSpace,
          inCodes = blendsInCodes,
        )
      return image
        .stepped(resolved.effectsUnderFill, frame)
        .fadedAt(state, span, time)
        .stepped(resolved.effectsOverFill, frame)
    }

    val laid = image.laidAt(size, rect)
    val graded =
      laid.stepped(
        resolved.effectsUnderFill,
        frame,
        layout = CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble()),
      )
    val background = image.fillImage(fill, size, state.encodedTransfer, state.compositionAttributes.colorSpace)
    val flattened = graded.over(background, mask = laid, size = size, inCodes = blendsInCodes)
    return flattened.fadedAt(state, span, time).stepped(resolved.effectsOverFill, frame)
  }

  private fun CIImage.fadedAt(
    state: ChainSnapshot,
    span: ClipSpan?,
    time: Duration,
  ): CIImage {
    val slot = outputSlotOf(time, state.output.frameRate)
    val edge = span?.edgeAt(slot) ?: return this
    val colour = (edge.partner as TransitionPartner.Colour).color
    val size = state.output.size
    val target =
      CIImage(color = fillCIColor(colour, state.encodedTransfer))
        .imageByCroppingToRect(CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble()))
    val progress = transitionProgressAt(slot, edge.slots, edge.easing)
    val entering = edge === span.transitionIn
    return if (entering) target.dissolvedInCodes(this, progress) else dissolvedInCodes(target, progress)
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

private const val UNDRAWN_TRANSITION =
  "A transition is mixed in BT.709 codes on a plan this backend transcodes, so a kept HDR grade or a copy of the " +
    "clips has no frame to draw it on."

private class StepFailure(
  val specId: EffectId,
  val reason: String,
) : Exception(reason)
