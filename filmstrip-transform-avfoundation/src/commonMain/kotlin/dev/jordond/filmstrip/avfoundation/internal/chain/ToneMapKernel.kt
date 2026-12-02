package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.media.HdrTransfer
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretObjCPointer
import kotlinx.cinterop.objcPtr
import platform.CoreImage.CIColorKernel
import platform.CoreImage.CIImage
import platform.CoreImage.CIKernel
import platform.Foundation.NSSelectorFromString
import platform.darwin.NSObjectProtocol

private val PQ_KERNEL: CIColorKernel? by lazy { compiledToneMapKernel(HdrTransfer.Pq) }

private val HLG_KERNEL: CIColorKernel? by lazy { compiledToneMapKernel(HdrTransfer.Hlg) }

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.toneMapped(transfer: HdrTransfer): CIImage {
  val kernel =
    when (transfer) {
      HdrTransfer.Pq -> PQ_KERNEL
      HdrTransfer.Hlg -> HLG_KERNEL
    } ?: error(TONE_MAP_KERNEL_LIMIT)
  return kernel.applyWithExtent(extent, arguments = listOf(this)) ?: error(TONE_MAP_KERNEL_LIMIT)
}

internal fun toneMapKernelLimit(
  kernelsExist: Boolean = metalKernelsExist(),
  compiles: () -> Boolean = { PQ_KERNEL != null && HLG_KERNEL != null },
): String? = TONE_MAP_KERNEL_LIMIT.takeUnless { kernelsExist && compiles() }

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun metalKernelsExist(): Boolean =
  interpretObjCPointer<NSObjectProtocol>(
    CIKernel.objcPtr(),
  ).respondsToSelector(NSSelectorFromString(KERNELS_FROM_SOURCE))

internal const val METAL_KERNEL_NEED: String =
  "a Core Image Metal kernel, which takes an Apple6 GPU on iOS or on macOS 12, and this device cannot compile one."

internal const val TONE_MAP_KERNEL_LIMIT: String =
  "Tone mapping HDR to SDR on Apple runs $METAL_KERNEL_NEED Use HdrMode.KeepHdr to keep the grade instead."

@OptIn(ExperimentalForeignApi::class)
private fun compiledToneMapKernel(transfer: HdrTransfer): CIColorKernel? =
  CIKernel
    .kernelsWithMetalString(toneMapMetal(transfer), error = null)
    ?.filterIsInstance<CIColorKernel>()
    ?.firstOrNull { it.name == TONE_MAP_KERNEL }

private const val KERNELS_FROM_SOURCE = "kernelsWithMetalString:error:"
