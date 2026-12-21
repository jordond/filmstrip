package dev.jordond.filmstrip.effects.filters.glitch

import dev.jordond.filmstrip.effect.CoreImageEffect
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effects.color.inCodesOf
import dev.jordond.filmstrip.effects.filters.internal.HASH_MASK
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretObjCPointer
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectInset
import platform.CoreImage.CIKernel
import platform.CoreImage.CIVector
import platform.Foundation.NSSelectorFromString
import platform.darwin.NSObjectProtocol
import kotlin.time.DurationUnit

private val KERNEL: CIKernel? by lazy { compiledKernel() }

internal fun glitchResolution(
  glitch: Glitch,
  limit: String?,
): EffectResolution =
  if (limit != null) {
    EffectResolution.Unsupported(glitch.id, limit)
  } else {
    EffectResolution.Resolved(PlatformEffect(glitchStep(glitch)))
  }

@OptIn(ExperimentalForeignApi::class)
internal fun glitchStep(glitch: Glitch): CoreImageEffect {
  val params = GlitchParams.of(glitch)
  val seed = (glitch.seed and HASH_MASK).toDouble()

  return CoreImageEffect { image, frame ->
    val kernel = KERNEL ?: error(GLITCH_KERNEL_LIMIT)
    val extent = image.extent
    val (x, y, width, height) = extent.useContents { listOf(origin.x, origin.y, size.width, size.height) }
    val exactTick = GlitchSignal.tickAt(frame.compositionTime.toDouble(DurationUnit.SECONDS))
    val strength = GlitchSignal.burstAt(glitch.seed, exactTick, params)?.strength ?: 0.0
    val split = GlitchSignal.channelSplit(glitch.seed, exactTick, params)
    val below = GlitchBlocks.breakBelow(strength, params).toDouble()

    inCodesOf(frame.attributes.colorSpace) { toCodes ->
      kernel.applyWithExtent(
        extent,
        roiCallback = { _, rect -> glitchSourceRegion(rect, width, height, params) },
        arguments =
          listOf(
            toCodes(image).imageByClampingToExtent(),
            CIVector.vectorWithX(x, Y = y, Z = width, W = height),
            CIVector.vectorWithX(seed, Y = (exactTick and HASH_MASK).toDouble(), Z = below),
            CIVector.vectorWithX(strength, Y = split, Z = params.bandShift, W = params.tearShift),
          ),
      ) ?: error(GLITCH_KERNEL_LIMIT)
    }
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun glitchSourceRegion(
  rect: CValue<CGRect>,
  width: Double,
  height: Double,
  params: GlitchParams,
): CValue<CGRect> {
  val blocks = if (params.blockChance > 0.0) GlitchBlocks.reachPx(height.toInt()).toDouble() else 0.0
  return CGRectInset(
    rect,
    -(GlitchSignal.widestReach(params) * width + blocks + SAMPLE_MARGIN),
    -(blocks + if (blocks > 0.0) SAMPLE_MARGIN else 0.0),
  )
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun glitchKernelLimit(
  kernelsExist: Boolean =
    interpretObjCPointer<NSObjectProtocol>(
      CIKernel.objcPtr(),
    ).respondsToSelector(NSSelectorFromString(KERNELS_FROM_SOURCE)),
  compiles: () -> Boolean = { KERNEL != null },
): String? = GLITCH_KERNEL_LIMIT.takeUnless { kernelsExist && compiles() }

internal const val GLITCH_KERNEL_LIMIT: String =
  "Glitch on Apple runs a Core Image Metal kernel, which takes an Apple6 GPU on iOS or on macOS 12, and this device " +
    "cannot compile one."

@OptIn(ExperimentalForeignApi::class)
private fun compiledKernel(): CIKernel? =
  CIKernel
    .kernelsWithMetalString(glitchMetal(), error = null)
    ?.filterIsInstance<CIKernel>()
    ?.firstOrNull { it.name == GLITCH_KERNEL }

private const val KERNELS_FROM_SOURCE = "kernelsWithMetalString:error:"

private const val SAMPLE_MARGIN = 2.0
