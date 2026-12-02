package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.canonicalOrder
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.FoldedSpec
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.fusedColorMatrices
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.geometry.MeasuredFrame
import dev.jordond.filmstrip.transform.internal.geometry.OpaqueTracker
import dev.jordond.filmstrip.transform.internal.geometry.frameAfter
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect

internal class LoweringTarget(
  val outputSize: Size,
  val capabilities: RenderCapabilities,
  val frameRate: FrameRate,
  val hdrTransfer: HdrTransfer?,
  val previewClock: PreviewClock? = null,
)

internal class StageLowering(
  private val resolvers: List<EffectResolver>,
  private val unclaimedMessage: (EffectId) -> String,
) {
  private val catalogue: Int = resolvers.indexOfFirst { it is BuiltInEffectResolver }

  private val overriding: List<EffectResolver> = if (catalogue < 0) emptyList() else resolvers.take(catalogue)

  fun lowerStages(
    stages: List<List<EffectSpec>>,
    inputSize: Size,
    layoutSize: Size,
    span: TimeRange,
    target: LoweringTarget,
    storedSize: Size = inputSize,
    sourceHasAlpha: Boolean = false,
  ): List<LoweredEffect> {
    var measured = MeasuredFrame(inputSize)
    var layout = MeasuredFrame(layoutSize)
    var stored = storedSize
    val colorSpace = if (target.hdrTransfer != null) ColorSpace.Bt2020 else ColorSpace.Bt709
    val attributesAt = { frame: Size, laidOut: Size, held: Size, opaque: NormalizedRect? ->
      Attributes(
        frame,
        target.outputSize,
        laidOut,
        colorSpace,
        target.hdrTransfer,
        target.frameRate,
        span,
        held,
        opaque,
        target.previewClock,
      )
    }
    val ordered = stages.flatMap { canonicalOrder(it) }
    val tracker = OpaqueTracker(sourceHasAlpha)
    val chain =
      foldedChain(
        ordered,
        overriddenColor(ordered, inputSize, layoutSize, storedSize, target.capabilities, sourceHasAlpha, attributesAt),
      )

    return chain.entries.mapIndexed { position, entry ->
      val spec = entry.spec
      stored = storedAt(spec, measured.size, stored)
      val attributes = attributesAt(measured.size, layout.size, stored, tracker.before(spec))
      val resolution =
        chain.resolutions[position]
          ?: resolvers.firstNotNullOfOrNull { it.resolve(spec, target.capabilities, attributes) }

      val after = frameAfter(spec, measured)
      stored = storedAfter(measured.size, after.size, stored)
      tracker.advance(spec, measured.size, after.size)
      measured = after
      layout = frameAfter(spec, layout)

      when (resolution) {
        is EffectResolution.Resolved -> {
          LoweredEffect(spec, entry.sources, resolution.effect, null)
        }
        is EffectResolution.Degraded -> {
          LoweredEffect(spec, entry.sources, resolution.effect, null, resolution.causes.map { it.message })
        }
        is EffectResolution.Unsupported -> {
          LoweredEffect(spec, entry.sources, null, resolution.message)
        }
        is EffectResolution.Failed -> {
          LoweredEffect(spec, entry.sources, null, null, failed = resolution.error)
        }
        null -> {
          LoweredEffect(spec, entry.sources, null, unclaimedMessage(entry.sources.authoredIds()))
        }
      }
    }
  }

  private fun overriddenColor(
    ordered: List<EffectSpec>,
    inputSize: Size,
    layoutSize: Size,
    storedSize: Size,
    capabilities: RenderCapabilities,
    sourceHasAlpha: Boolean,
    attributesAt: (Size, Size, Size, NormalizedRect?) -> Attributes,
  ): Map<Int, EffectResolution> {
    if (overriding.isEmpty()) return emptyMap()

    val color = ordered.map { colorMatrixOf(it) != null }
    val claimed = mutableMapOf<Int, EffectResolution>()
    var measured = MeasuredFrame(inputSize)
    var layout = MeasuredFrame(layoutSize)
    var stored = storedSize
    val tracker = OpaqueTracker(sourceHasAlpha)

    ordered.forEachIndexed { index, spec ->
      val folds = color[index] && (color.getOrElse(index - 1) { false } || color.getOrElse(index + 1) { false })
      stored = storedAt(spec, measured.size, stored)
      if (folds) {
        val attributes = attributesAt(measured.size, layout.size, stored, tracker.before(spec))
        overriding.firstNotNullOfOrNull { it.resolve(spec, capabilities, attributes) }?.let { claimed[index] = it }
      }
      val after = frameAfter(spec, measured)
      stored = storedAfter(measured.size, after.size, stored)
      tracker.advance(spec, measured.size, after.size)
      measured = after
      layout = frameAfter(spec, layout)
    }

    return claimed
  }
}

private fun storedAt(
  spec: EffectSpec,
  size: Size,
  stored: Size,
): Size = if (spec.stage.takesSquarePixels) size else stored

private fun storedAfter(
  size: Size,
  after: Size,
  stored: Size,
): Size = if (after == size) stored else after

private fun foldedChain(
  ordered: List<EffectSpec>,
  overridden: Map<Int, EffectResolution>,
): FoldedChain {
  if (overridden.isEmpty()) return FoldedChain(ordered.fusedColorMatrices(), emptyMap())

  val entries = mutableListOf<FoldedSpec>()
  val resolutions = mutableMapOf<Int, EffectResolution>()
  var start = 0

  overridden.keys.sorted().forEach { index ->
    entries += ordered.subList(start, index).fusedColorMatrices()
    resolutions[entries.size] = overridden.getValue(index)
    entries += FoldedSpec(ordered[index], listOf(ordered[index]))
    start = index + 1
  }
  entries += ordered.subList(start, ordered.size).fusedColorMatrices()

  return FoldedChain(entries, resolutions)
}

private class FoldedChain(
  val entries: List<FoldedSpec>,
  val resolutions: Map<Int, EffectResolution>,
)

private fun List<EffectSpec>.authoredIds(): EffectId = EffectId(map { it.id }.joinToString(", "))

internal class LoweredEffect(
  val spec: EffectSpec,
  val sources: List<EffectSpec>,
  effect: PlatformEffect?,
  val unsupported: String?,
  degradedMessages: List<String> = emptyList(),
  val failed: FilmstripError? = null,
) {
  val degraded: List<Pair<EffectId, String>> =
    sources.flatMap { source -> degradedMessages.map { source.id to it } }

  val resolvedEffect: ResolvedEffect? =
    effect?.let { ResolvedEffect(sources.authoredIds(), it, sources.first().stage) }
}
