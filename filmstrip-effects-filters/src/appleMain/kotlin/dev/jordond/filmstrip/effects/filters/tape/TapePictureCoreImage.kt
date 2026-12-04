package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.effect.CoreImageEffect
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.effects.color.inCodesOf
import dev.jordond.filmstrip.effects.filters.internal.HASH_MASK
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretObjCPointer
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectInset
import platform.CoreImage.CIImage
import platform.CoreImage.CIKernel
import platform.CoreImage.CIVector
import platform.Foundation.NSSelectorFromString
import platform.darwin.NSObjectProtocol
import kotlin.time.DurationUnit

/**
 * Compiled once and shared by every frame of every plan.
 *
 * Null when this device cannot compile the kernel, which is what [tapePictureKernelLimit] reports.
 */
private val KERNEL: CIKernel? by lazy { compiledKernel() }

/**
 * [look] as a Core Image step, or refused by name with [limit] when this device has one.
 */
internal fun tapePictureResolution(
  look: TapeLook,
  limit: String?,
  previewClock: PreviewClock? = null,
): EffectResolution =
  if (limit != null) {
    EffectResolution.Unsupported(look.id, limit)
  } else {
    EffectResolution.Resolved(PlatformEffect(tapePictureStep(look, previewClock)))
  }

/**
 * The Core Image step that draws [look], on the frame's own codes.
 *
 * A frame's pattern comes from a [TapePictureFrame] at its composition time, under [previewClock], and its
 * extent alone, so without a clock a seek or a smaller render shows the same tape. The kernel reads only as far along
 * its row as [TapePictureParams.widestReach] goes, and the frame is held at its last column past that edge, where
 * [tapePictureMetal] paints black.
 *
 * @throws IllegalStateException When the kernel will not run, which [tapePictureKernelLimit] refused at plan time.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun tapePictureStep(
  look: TapeLook,
  previewClock: PreviewClock? = null,
): CoreImageEffect {
  val seed = (look.seed and HASH_MASK).toDouble()

  return CoreImageEffect { image, frame ->
    val kernel = KERNEL ?: error(TAPE_PICTURE_KERNEL_LIMIT)
    val extent = image.extent
    val (x, y, width, height) = extent.useContents { listOf(origin.x, origin.y, size.width, size.height) }
    val at =
      TapePictureFrame.of(
        look,
        frame.compositionTime.toDouble(DurationUnit.SECONDS),
        frame.attributes.span,
        previewClock,
      )
    val params = at.params
    val reach = params.widestReach * width + SAMPLE_MARGIN
    val tick = at.tick and HASH_MASK
    val place = TapePictureSignal.trackingBand(look.seed, at.tick, params)
    val blur = CIVector.vectorWithX(params.lumaSigma, Y = params.chromaSigma, Z = params.wideSigma, W = params.haloGain)
    val shifts = CIVector.vectorWithX(params.jitter, Y = params.wave, Z = params.headShift, W = params.chromaShift)
    val noise =
      CIVector.vectorWithX(params.lumaNoise, Y = params.chromaNoise, Z = params.dropoutChance, W = params.desaturation)
    val band =
      CIVector.vectorWithX(
        params.trackingShift,
        Y = params.trackingNoise,
        Z = params.trackingSnow,
        W = params.dropoutLength,
      )
    val track =
      CIVector.vectorWithX(place.centre, Y = place.strength, Z = params.trackingHalfHeight, W = params.lift)

    inCodesOf(frame.attributes.colorSpace) { toCodes ->
      kernel.applyWithExtent(
        extent,
        roiCallback = { _, rect -> CGRectInset(rect, -reach, 0.0) },
        arguments =
          listOf(
            toCodes(image).imageByClampingToExtent(),
            CIVector.vectorWithX(x, Y = y, Z = width, W = height),
            CIVector.vectorWithX(seed, Y = tick.toDouble(), Z = params.trackingChromaLoss, W = params.snow),
            blur,
            shifts,
            noise,
            track,
            band,
          ),
      ) ?: error(TAPE_PICTURE_KERNEL_LIMIT)
    }
  }
}

/**
 * Why this device cannot draw a [TapeLook], or null when it can.
 *
 * A compile is what settles it, since a device's GPU family and its dynamic library support do not agree with what the
 * simulator really renders.
 *
 * @param kernelsExist Whether this OS has the call that compiles a Metal kernel from source.
 * @param compiles Whether the kernel really compiles, only asked when [kernelsExist].
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun tapePictureKernelLimit(
  kernelsExist: Boolean =
    interpretObjCPointer<NSObjectProtocol>(
      CIKernel.objcPtr(),
    ).respondsToSelector(NSSelectorFromString(KERNELS_FROM_SOURCE)),
  compiles: () -> Boolean = { KERNEL != null },
): String? = TAPE_PICTURE_KERNEL_LIMIT.takeUnless { kernelsExist && compiles() }

/**
 * What a plan is refused with on a device that cannot run the kernel.
 */
internal const val TAPE_PICTURE_KERNEL_LIMIT: String =
  "A tape look on Apple runs a Core Image Metal kernel, which takes an Apple6 GPU on iOS or on macOS 12, and this " +
    "device cannot compile one."

@OptIn(ExperimentalForeignApi::class)
private fun compiledKernel(): CIKernel? =
  CIKernel
    .kernelsWithMetalString(tapePictureMetal(), error = null)
    ?.filterIsInstance<CIKernel>()
    ?.firstOrNull { it.name == TAPE_PICTURE_KERNEL }

private const val KERNELS_FROM_SOURCE = "kernelsWithMetalString:error:"

// One more pixel than a tap's reach, since a tap lands between two pixels and reads both.
private const val SAMPLE_MARGIN = 2.0
