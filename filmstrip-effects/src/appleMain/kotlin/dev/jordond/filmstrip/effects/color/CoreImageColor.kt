package dev.jordond.filmstrip.effects.color

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.SDR_DISPLAY_GAMMA
import dev.jordond.filmstrip.color.brightnessDisplayGain
import dev.jordond.filmstrip.color.displayLightCeiling
import dev.jordond.filmstrip.color.hlgSignalFromSdrSignal
import dev.jordond.filmstrip.color.sdrSignalCeiling
import dev.jordond.filmstrip.color.sdrSignalCeilingDouble
import dev.jordond.filmstrip.color.sdrSignalFromHlgSignal
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRef
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.kCGColorSpaceExtendedLinearITUR_2020
import platform.CoreGraphics.kCGColorSpaceITUR_2020
import platform.CoreGraphics.kCGColorSpaceITUR_2100_HLG
import platform.CoreImage.CIImage
import platform.CoreImage.CIVector
import platform.CoreVideo.CVImageBufferCreateColorSpaceFromAttachments
import platform.CoreVideo.kCVImageBufferColorPrimariesKey
import platform.CoreVideo.kCVImageBufferColorPrimaries_ITU_R_709_2
import platform.CoreVideo.kCVImageBufferTransferFunctionKey
import platform.CoreVideo.kCVImageBufferTransferFunction_ITU_R_709_2
import platform.CoreVideo.kCVImageBufferYCbCrMatrixKey
import platform.CoreVideo.kCVImageBufferYCbCrMatrix_ITU_R_709_2
import platform.Foundation.NSData
import platform.Foundation.NSNull
import platform.Foundation.create

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.withColorMatrix(
  matrix: ColorMatrix,
  transfer: HdrTransfer?,
  colorSpace: ColorSpace,
): CIImage {
  if (matrix.isIdentity) return this
  val scale = matrix.uniformScale
  if (transfer == HdrTransfer.Pq && scale != null) {
    val gain = brightnessDisplayGain(scale)

    return inPrimariesOf(colorSpace) {
      recombined(scaleMatrix(gain, gain, gain)).clampedTo(transfer.displayLightCeiling)
    }
  }
  if (transfer != null) return inSignalOf(transfer, colorSpace) { signal -> signal.recombined(matrix) }

  return inCodesOf(colorSpace) { toCodes ->
    toCodes(this).recombined(matrix).imageByApplyingFilter("CIColorClamp")
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.inSignalOf(
  transfer: HdrTransfer?,
  colorSpace: ColorSpace,
  block: (CIImage) -> CIImage,
): CIImage =
  when (transfer) {
    null -> {
      inCodesOf(colorSpace) { toCodes -> block(toCodes(this)) }
    }
    HdrTransfer.Pq -> {
      inPrimariesOf(colorSpace) {
        block(raisedTo(1.0 / SDR_DISPLAY_GAMMA))
          .clampedTo(transfer.sdrSignalCeiling)
          .raisedTo(SDR_DISPLAY_GAMMA)
      }
    }
    HdrTransfer.Hlg -> {
      inHlgCodes { codes ->
        block(codes.curvedBy(SDR_SIGNAL_FROM_HLG))
          .clampedTo(transfer.sdrSignalCeiling)
          .curvedBy(HLG_FROM_SDR_SIGNAL)
      }
    }
  }

/**
 * Runs [block] on the code values an SDR frame in [colorSpace] is written with, and carries what it
 * returns back to the working space.
 *
 * Core Image decodes a frame into its linear working space through the color space the frame is
 * tagged with. [block] is handed the step that inverts that decode, so every image it moves through
 * that step carries the frame's own codes, the values the other backends read straight off the
 * buffer.
 */
@InternalFilmstripApi
@OptIn(ExperimentalForeignApi::class)
public inline fun inCodesOf(
  colorSpace: ColorSpace,
  block: (toCodes: (CIImage) -> CIImage) -> CIImage,
): CIImage {
  val space = colorSpace.createCodeSpace()

  try {
    val encoded = block { image -> image.imageByColorMatchingWorkingSpaceToColorSpace(space) ?: image }
    return encoded.imageByColorMatchingColorSpaceToWorkingSpace(space) ?: encoded
  } finally {
    CGColorSpaceRelease(space)
  }
}

/**
 * Creates the color space an SDR frame in this space holds its codes in. The caller releases it.
 *
 * BT.2020 gets Core Graphics' named BT.2020 space. Every other space gets the one CoreVideo builds
 * from a buffer tagged with BT.709 primaries, transfer and matrix, the space AVFoundation decodes an
 * SDR source frame through and encodes an SDR composition's output through. A color tagged with it
 * lands in the buffer as the codes it was given, so an SDR effect, fill or overlay uses it to work on
 * the frame's own codes.
 */
@InternalFilmstripApi
@OptIn(ExperimentalForeignApi::class)
public fun ColorSpace.createCodeSpace(): CGColorSpaceRef? {
  if (this == ColorSpace.Bt2020) return CGColorSpaceCreateWithName(kCGColorSpaceITUR_2020)

  val attachments =
    CFDictionaryCreateMutable(null, BT709_TAGS, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
  CFDictionarySetValue(attachments, kCVImageBufferColorPrimariesKey, kCVImageBufferColorPrimaries_ITU_R_709_2)
  CFDictionarySetValue(attachments, kCVImageBufferTransferFunctionKey, kCVImageBufferTransferFunction_ITU_R_709_2)
  CFDictionarySetValue(attachments, kCVImageBufferYCbCrMatrixKey, kCVImageBufferYCbCrMatrix_ITU_R_709_2)
  try {
    return CVImageBufferCreateColorSpaceFromAttachments(attachments)
  } finally {
    CFRelease(attachments)
  }
}

private const val BT709_TAGS = 3L

@OptIn(ExperimentalForeignApi::class)
private inline fun CIImage.inPrimariesOf(
  colorSpace: ColorSpace,
  block: CIImage.() -> CIImage,
): CIImage {
  if (colorSpace != ColorSpace.Bt2020) return block()
  val space = CGColorSpaceCreateWithName(kCGColorSpaceExtendedLinearITUR_2020) ?: return block()

  try {
    val moved = imageByColorMatchingWorkingSpaceToColorSpace(space) ?: return block()

    return moved.block().imageByColorMatchingColorSpaceToWorkingSpace(space) ?: block()
  } finally {
    CGColorSpaceRelease(space)
  }
}

@OptIn(ExperimentalForeignApi::class)
private inline fun CIImage.inHlgCodes(block: (CIImage) -> CIImage): CIImage {
  val space = CGColorSpaceCreateWithName(kCGColorSpaceITUR_2100_HLG) ?: error(NO_HLG_SPACE)

  try {
    val codes = imageByColorMatchingWorkingSpaceToColorSpace(space) ?: error(NO_HLG_SPACE)

    return block(codes).imageByColorMatchingColorSpaceToWorkingSpace(space) ?: error(NO_HLG_SPACE)
  } finally {
    CGColorSpaceRelease(space)
  }
}

private const val NO_HLG_SPACE = "Core Image has no BT.2100 HLG color space to read an HLG grade through."

private class ChannelCurve(
  val data: NSData,
  val end: Double,
)

private val SDR_SIGNAL_FROM_HLG: ChannelCurve by lazy { channelCurve(1.0, ::sdrSignalFromHlgSignal) }

private val HLG_FROM_SDR_SIGNAL: ChannelCurve by lazy {
  channelCurve(HdrTransfer.Hlg.sdrSignalCeilingDouble, ::hlgSignalFromSdrSignal)
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun channelCurve(
  end: Double,
  curve: (Double) -> Double,
): ChannelCurve {
  val table = FloatArray(CURVE_ENTRIES * CHANNELS) { curve(end * (it / CHANNELS) / (CURVE_ENTRIES - 1)).toFloat() }
  val data =
    table.usePinned {
      NSData.create(bytes = it.addressOf(0), length = (table.size * Float.SIZE_BYTES).convert())
    }

  return ChannelCurve(data, end)
}

private const val CURVE_ENTRIES = 1_024
private const val CHANNELS = 3

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.curvedBy(curve: ChannelCurve): CIImage =
  imageByApplyingFilter(
    "CIColorCurves",
    mapOf(
      "inputCurvesData" to curve.data,
      "inputCurvesDomain" to CIVector.vectorWithX(0.0, Y = curve.end),
      "inputColorSpace" to NSNull.`null`(),
    ),
  )

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.raisedTo(power: Double): CIImage =
  imageByApplyingFilter(
    "CIGammaAdjust",
    mapOf("inputPower" to power),
  )

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.clampedTo(ceiling: Float): CIImage =
  imageByApplyingFilter(
    "CIColorClamp",
    mapOf(
      "inputMinComponents" to vector(0f, 0f, 0f, 0f),
      "inputMaxComponents" to vector(ceiling, ceiling, ceiling, 1f),
    ),
  )

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.recombined(matrix: ColorMatrix): CIImage =
  imageByApplyingFilter(
    "CIColorMatrix",
    mapOf(
      "inputRVector" to vector(matrix.rr, matrix.rg, matrix.rb, matrix.rBias),
      "inputGVector" to vector(matrix.gr, matrix.gg, matrix.gb, matrix.gBias),
      "inputBVector" to vector(matrix.br, matrix.bg, matrix.bb, matrix.bBias),
      "inputAVector" to vector(0f, 0f, 0f, 1f),
      "inputBiasVector" to vector(0f, 0f, 0f, 0f),
    ),
  )

@OptIn(ExperimentalForeignApi::class)
private fun vector(
  x: Float,
  y: Float,
  z: Float,
  w: Float,
): CIVector = CIVector.vectorWithX(x.toDouble(), y.toDouble(), z.toDouble(), w.toDouble())
