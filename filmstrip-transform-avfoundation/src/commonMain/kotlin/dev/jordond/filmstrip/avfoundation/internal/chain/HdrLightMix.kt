package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.color.BT2020_LUMA_B
import dev.jordond.filmstrip.color.BT2020_LUMA_G
import dev.jordond.filmstrip.color.BT2020_LUMA_R
import dev.jordond.filmstrip.color.HLG_A
import dev.jordond.filmstrip.color.HLG_B
import dev.jordond.filmstrip.color.HLG_C
import dev.jordond.filmstrip.color.HLG_SYSTEM_GAMMA
import dev.jordond.filmstrip.color.PQ_C1
import dev.jordond.filmstrip.color.PQ_C2
import dev.jordond.filmstrip.color.PQ_C3
import dev.jordond.filmstrip.color.PQ_M1
import dev.jordond.filmstrip.color.PQ_M2
import dev.jordond.filmstrip.media.HdrTransfer
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGRect
import platform.CoreImage.CIColorKernel
import platform.CoreImage.CIImage
import platform.CoreImage.CIKernel
import platform.Foundation.NSNumber

private val PQ_KERNELS: Map<String, CIColorKernel>? by lazy { compiledLightKernels(HdrTransfer.Pq) }

private val HLG_KERNELS: Map<String, CIColorKernel>? by lazy { compiledLightKernels(HdrTransfer.Hlg) }

private val PQ_MIX_KERNEL: CIColorKernel? get() = PQ_KERNELS?.get(LIGHT_MIX_KERNEL)

private val HLG_MIX_KERNEL: CIColorKernel? get() = HLG_KERNELS?.get(LIGHT_MIX_KERNEL)

private val PQ_LAYER_KERNEL: CIColorKernel? get() = PQ_KERNELS?.get(LAYER_MIX_KERNEL)

private val HLG_LAYER_KERNEL: CIColorKernel? get() = HLG_KERNELS?.get(LAYER_MIX_KERNEL)

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.dissolvedInLight(
  to: CIImage,
  progress: Double,
  transfer: HdrTransfer,
): CIImage {
  if (progress >= 1.0) return to
  if (progress <= 0.0) return this
  val kernel =
    when (transfer) {
      HdrTransfer.Pq -> PQ_MIX_KERNEL
      HdrTransfer.Hlg -> HLG_MIX_KERNEL
    } ?: error(LIGHT_MIX_KERNEL_LIMIT)
  val space = CGColorSpaceCreateWithName(transfer.colorSpaceName()) ?: error(NO_HDR_SPACE)

  try {
    val from = imageByColorMatchingWorkingSpaceToColorSpace(space) ?: error(NO_HDR_SPACE)
    val into = to.imageByColorMatchingWorkingSpaceToColorSpace(space) ?: error(NO_HDR_SPACE)
    val mixed =
      kernel.applyWithExtent(extent, arguments = listOf(from, into, NSNumber(double = progress)))
        ?: error(LIGHT_MIX_KERNEL_LIMIT)
    return mixed.imageByColorMatchingColorSpaceToWorkingSpace(space) ?: error(NO_HDR_SPACE)
  } finally {
    CGColorSpaceRelease(space)
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.layeredInLight(
  over: CIImage,
  weight: Double,
  scissor: CValue<CGRect>,
  transfer: HdrTransfer,
): CIImage {
  if (weight <= 0.0) return this
  val kernel =
    when (transfer) {
      HdrTransfer.Pq -> PQ_LAYER_KERNEL
      HdrTransfer.Hlg -> HLG_LAYER_KERNEL
    } ?: error(LIGHT_MIX_KERNEL_LIMIT)
  val space = CGColorSpaceCreateWithName(transfer.colorSpaceName()) ?: error(NO_HDR_SPACE)

  try {
    val beneath = imageByColorMatchingWorkingSpaceToColorSpace(space) ?: error(NO_HDR_SPACE)
    val above = over.imageByColorMatchingWorkingSpaceToColorSpace(space) ?: error(NO_HDR_SPACE)
    val mixed =
      kernel.applyWithExtent(scissor, arguments = listOf(beneath, above, NSNumber(double = weight)))
        ?: error(LIGHT_MIX_KERNEL_LIMIT)
    val drawn = mixed.imageByCompositingOverImage(beneath)
    return drawn.imageByColorMatchingColorSpaceToWorkingSpace(space) ?: error(NO_HDR_SPACE)
  } finally {
    CGColorSpaceRelease(space)
  }
}

internal fun lightMixKernelLimit(
  kernelsExist: Boolean = metalKernelsExist(),
  compiles: () -> Boolean = {
    PQ_MIX_KERNEL != null && HLG_MIX_KERNEL != null && PQ_LAYER_KERNEL != null && HLG_LAYER_KERNEL != null
  },
): String? = LIGHT_MIX_KERNEL_LIMIT.takeUnless { kernelsExist && compiles() }

internal fun lightMixMetal(transfer: HdrTransfer): String =
  """
  #include <metal_stdlib>
  #include <CoreImage/CoreImage.h>
  using namespace metal;
  ${lightMetal(transfer)}
  extern "C" { namespace coreimage {
    [[stitchable]] float4 $LIGHT_MIX_KERNEL(sample_t from, sample_t to, float progress) {
      float3 earlier = displayLight(clamp(from.rgb, 0.0f, 1.0f));
      float3 later = displayLight(clamp(to.rgb, 0.0f, 1.0f));
      float3 mixed = later * progress + earlier * (1.0f - progress);
      return float4(clamp(signalOf(mixed), 0.0f, 1.0f), mix(from.a, to.a, progress));
    }
    [[stitchable]] float4 $LAYER_MIX_KERNEL(sample_t under, sample_t over, float weight) {
      if (over.a <= 0.0f || weight <= 0.0f) return under;
      float share = clamp(weight * over.a, 0.0f, 1.0f);
      float3 above = displayLight(clamp(over.rgb / over.a, 0.0f, 1.0f));
      float3 beneath = displayLight(clamp(under.rgb, 0.0f, 1.0f));
      float3 mixed = above * share + beneath * (1.0f - share);
      return float4(clamp(signalOf(mixed), 0.0f, 1.0f), under.a);
    }
  }}
  """.trimIndent()

private fun lightMetal(transfer: HdrTransfer): String =
  when (transfer) {
    HdrTransfer.Pq -> PQ_LIGHT_METAL
    HdrTransfer.Hlg -> HLG_LIGHT_METAL
  }

private val PQ_LIGHT_METAL =
  """
  static float3 displayLight(float3 signal) {
    float3 encoded = pow(signal, float3(1.0f / ${PQ_M2.metal()}));
    float3 numerator = max(encoded - ${PQ_C1.metal()}, 0.0f);
    float3 denominator = ${PQ_C2.metal()} - ${PQ_C3.metal()} * encoded;
    return pow(numerator / denominator, float3(1.0f / ${PQ_M1.metal()}));
  }
  static float3 signalOf(float3 light) {
    float3 raised = pow(max(light, 0.0f), float3(${PQ_M1.metal()}));
    float3 ratio = (${PQ_C1.metal()} + ${PQ_C2.metal()} * raised) / (1.0f + ${PQ_C3.metal()} * raised);
    return pow(ratio, float3(${PQ_M2.metal()}));
  }
  """.trimIndent()

private val HLG_LIGHT_METAL =
  """
  constant float3 lumaWeights = float3(${BT2020_LUMA_R.metal()}, ${BT2020_LUMA_G.metal()}, ${BT2020_LUMA_B.metal()});
  static float3 displayLight(float3 signal) {
    float3 low = signal * signal / 3.0f;
    float3 high = (exp((signal - ${HLG_C.metal()}) / ${HLG_A.metal()}) + ${HLG_B.metal()}) / 12.0f;
    float3 scene = select(low, high, signal > 0.5f);
    float luminance = max(dot(scene, lumaWeights), 0.0f);
    return scene * pow(luminance, ${(HLG_SYSTEM_GAMMA - 1.0).metal()});
  }
  static float3 signalOf(float3 light) {
    float3 display = max(light, 0.0f);
    float luminance = dot(display, lumaWeights);
    if (luminance <= 0.0f) return float3(0.0f);
    float divisor = pow(luminance, ${((HLG_SYSTEM_GAMMA - 1.0) / HLG_SYSTEM_GAMMA).metal()});
    float3 scene = clamp(display / divisor, 0.0f, 1.0f);
    float3 low = sqrt(3.0f * scene);
    float3 high = ${HLG_A.metal()} * log(12.0f * scene - ${HLG_B.metal()}) + ${HLG_C.metal()};
    return select(low, high, scene > 1.0f / 12.0f);
  }
  """.trimIndent()

internal const val LIGHT_MIX_KERNEL_LIMIT: String =
  "A transition or a layer on a kept HDR grade on Apple runs $METAL_KERNEL_NEED " +
    "Tone map the export with HdrMode.ToneMapToSdr."

private const val LIGHT_MIX_KERNEL = "dissolvedInLight"

private const val LAYER_MIX_KERNEL = "layeredInLight"

private const val NO_HDR_SPACE = "Core Image has no BT.2100 color space to mix a kept HDR grade in."

@OptIn(ExperimentalForeignApi::class)
private fun compiledLightKernels(transfer: HdrTransfer): Map<String, CIColorKernel>? {
  if (!metalKernelsExist()) return null
  return CIKernel
    .kernelsWithMetalString(lightMixMetal(transfer), error = null)
    ?.filterIsInstance<CIColorKernel>()
    ?.associateBy { it.name }
}
