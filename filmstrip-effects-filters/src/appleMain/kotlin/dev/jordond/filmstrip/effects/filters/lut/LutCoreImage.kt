package dev.jordond.filmstrip.effects.filters.lut

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.CoreImageEffect
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effects.color.inCodesOf
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.interpretObjCPointer
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreImage.CIImage
import platform.CoreImage.CIKernel
import platform.CoreImage.CIVector
import platform.CoreImage.kCIFormatRGBAf
import platform.Foundation.NSData
import platform.Foundation.NSSelectorFromString
import platform.Foundation.create
import platform.darwin.NSObjectProtocol

private val KERNEL: CIKernel? by lazy { compiledKernel() }

internal fun lutResolution(
  lut: Lut,
  limit: String?,
): EffectResolution =
  if (limit != null) {
    EffectResolution.Unsupported(lut.id, limit)
  } else {
    EffectResolution.Resolved(PlatformEffect(lutStep(lut)))
  }

@OptIn(ExperimentalForeignApi::class, InternalFilmstripApi::class)
internal fun lutStep(lut: Lut): CoreImageEffect {
  val table = lut.table.blended(lut.intensity)
  val atlas = floatAtlas(table)
  val atlasWidth = lutAtlasWidth(table.size) / 2
  val atlasHeight = lutAtlasHeight(table.size)
  val atlasRect = CGRectMake(0.0, 0.0, atlasWidth.toDouble(), atlasHeight.toDouble())
  val layout =
    CIVector.vectorWithX(
      table.size.toDouble(),
      Y = lutAtlasColumns(table.size).toDouble(),
      Z = atlasHeight.toDouble(),
    )
  return CoreImageEffect { image, frame ->
    val kernel = KERNEL ?: error(LUT_KERNEL_LIMIT)
    inCodesOf(frame.attributes.colorSpace) { toCodes ->
      kernel.applyWithExtent(
        image.extent,
        roiCallback = { index, rect -> if (index == ATLAS_ARGUMENT) atlasRect else rect },
        arguments = listOf(toCodes(image), atlas, layout),
      ) ?: error(LUT_KERNEL_LIMIT)
    }
  }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, InternalFilmstripApi::class)
internal fun floatAtlas(table: CubeLut): CIImage {
  val size = table.size
  val columns = lutAtlasColumns(size)
  val width = lutAtlasWidth(size) / 2
  val height = lutAtlasHeight(size)
  val floats = FloatArray(width * height * RGBA)
  forEachEntry(size) { index, red, green, blue ->
    val x = (blue % columns) * size + red
    val y = (blue / columns) * size + green
    val at = (y * width + x) * RGBA
    floats[at] = table.entries[index * CHANNELS]
    floats[at + 1] = table.entries[index * CHANNELS + 1]
    floats[at + 2] = table.entries[index * CHANNELS + 2]
    floats[at + CHANNELS] = 1f
  }
  val data =
    floats.usePinned { pinned ->
      NSData.create(bytes = pinned.addressOf(0), length = (floats.size * Float.SIZE_BYTES).convert())
    }
  return CIImage
    .imageWithBitmapData(
      data,
      bytesPerRow = (width * RGBA * Float.SIZE_BYTES).convert(),
      size = CGSizeMake(width.toDouble(), height.toDouble()),
      format = kCIFormatRGBAf,
      colorSpace = null,
    ).imageBySamplingNearest()
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun lutKernelLimit(
  kernelsExist: Boolean =
    interpretObjCPointer<NSObjectProtocol>(
      CIKernel.objcPtr(),
    ).respondsToSelector(NSSelectorFromString(KERNELS_FROM_SOURCE)),
  compiles: () -> Boolean = { KERNEL != null },
): String? = LUT_KERNEL_LIMIT.takeUnless { kernelsExist && compiles() }

internal const val LUT_KERNEL_LIMIT: String =
  "A LUT on Apple runs a Core Image Metal kernel, which takes an Apple6 GPU on iOS or on macOS 12, and this device " +
    "cannot compile one."

internal const val LUT_KERNEL: String = "filmstripLut"

internal fun lutMetal(): String =
  """
  #include <metal_stdlib>
  #include <CoreImage/CoreImage.h>
  using namespace metal;

  static float3 lutEntry(coreimage::sampler table, float3 layout, float red, float green, float blue) {
    float tile = fmod(blue, layout.y);
    float row = floor(blue / layout.y);
    float2 texel = float2(tile * layout.x + red + 0.5f, layout.z - (row * layout.x + green) - 0.5f);
    return table.sample(table.transform(texel)).rgb;
  }

  extern "C" { namespace coreimage {
    [[stitchable]] float4 $LUT_KERNEL(sampler frame, sampler table, float3 layout) {
      float4 texel = frame.sample(frame.coord());
      float3 straight = texel.a > 0.0f ? texel.rgb / texel.a : float3(0.0f);
      float last = layout.x - 1.0f;
      float3 position = clamp(straight, 0.0f, 1.0f) * last;
      float3 corner = min(floor(position), float3(last - 1.0f));
      float3 part = position - corner;
      float r = corner.r;
      float g = corner.g;
      float b = corner.b;
      float3 near = mix(
        mix(lutEntry(table, layout, r, g, b), lutEntry(table, layout, r + 1.0f, g, b), part.r),
        mix(lutEntry(table, layout, r, g + 1.0f, b), lutEntry(table, layout, r + 1.0f, g + 1.0f, b), part.r),
        part.g
      );
      float3 far = mix(
        mix(lutEntry(table, layout, r, g, b + 1.0f), lutEntry(table, layout, r + 1.0f, g, b + 1.0f), part.r),
        mix(
          lutEntry(table, layout, r, g + 1.0f, b + 1.0f),
          lutEntry(table, layout, r + 1.0f, g + 1.0f, b + 1.0f),
          part.r
        ),
        part.g
      );
      return float4(mix(near, far, part.b) * texel.a, texel.a);
    }
  }}
  """.trimIndent()

@OptIn(ExperimentalForeignApi::class)
private fun compiledKernel(): CIKernel? =
  CIKernel
    .kernelsWithMetalString(lutMetal(), error = null)
    ?.filterIsInstance<CIKernel>()
    ?.firstOrNull { it.name == LUT_KERNEL }

private const val KERNELS_FROM_SOURCE = "kernelsWithMetalString:error:"
private const val RGBA = 4

private const val ATLAS_ARGUMENT = 1
