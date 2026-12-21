package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.effects.color.createCodeSpace
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.AuthoredColors
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRef
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.kCGColorSpaceITUR_2100_HLG
import platform.CoreGraphics.kCGColorSpaceITUR_2100_PQ
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIFormatRGBAf
import kotlin.math.abs

internal fun sdrMiss(
  name: String,
  png: ByteArray,
  expected: Int,
  context: CIContext,
  tolerance: Float = SDR_TOLERANCE,
): String? =
  sdrMiss(
    name,
    png,
    AuthoredColors.channelsOf(expected).map { it.toFloat() },
    (expected ushr ALPHA_SHIFT) / MAX_CODE,
    context,
    tolerance,
  )

internal fun sdrMiss(
  name: String,
  png: ByteArray,
  color: List<Float>,
  alpha: Float,
  context: CIContext,
  tolerance: Float = SDR_TOLERANCE,
): String? {
  val read = drawnSdr(name, png, context)
  val codes = read.take(ALPHA)
  return when {
    codes.indices.any { abs(codes[it] - color[it]) > tolerance } -> "$name drew $codes, where its color is $color"
    abs(read[ALPHA] - alpha) > ALPHA_TOLERANCE -> "$name drew alpha ${read[ALPHA]}, not $alpha"
    else -> null
  }
}

internal fun drawnSdr(
  name: String,
  png: ByteArray,
  context: CIContext,
): List<Float> {
  val pixels = ImageSource.ofBytes(png).read().orFail(name)
  val read = pixels.enteringFrame(transfer = null, ColorSpace.Bt709).centreIn(context, ColorSpace.Bt709)
  return List(ALPHA) { read[it] / read[ALPHA] * MAX_CODE } + read[ALPHA]
}

internal fun drawnHdr(
  name: String,
  png: ByteArray,
  transfer: HdrTransfer,
  context: CIContext,
): Pair<List<Int>, Float> {
  val pixels = ImageSource.ofBytes(png).read().orFail(name)
  val read = pixels.enteringFrame(transfer, ColorSpace.Bt2020).centreIn(context, transfer)
  return tenBitCodesFromSignal(FloatArray(ALPHA) { read[it] / read[ALPHA] }).toList() to read[ALPHA]
}

internal fun hdrMiss(
  name: String,
  png: ByteArray,
  transfer: HdrTransfer,
  light: FloatArray,
  context: CIContext,
): String? {
  val (codes, alpha) = drawnHdr(name, png, transfer, context)
  val expected = tenBitCodesFromSignal(transfer.signalFromNits(light.copyOf(ALPHA))).toList()
  return when {
    codes.indices.any { abs(codes[it] - expected[it]) > HDR_TOLERANCE } -> "$name carried $codes, not $expected"
    abs(alpha - light[ALPHA]) > ALPHA_TOLERANCE -> "$name carried alpha $alpha, not ${light[ALPHA]}"
    else -> null
  }
}

internal fun dev.jordond.filmstrip.test.HdrPngPicture.samples(): ShortArray =
  ShortArray(CHANNELS) { texel[it].toShort() }

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.centreIn(
  context: CIContext,
  colorSpace: ColorSpace,
): FloatArray = centreIn(context, checkNotNull(colorSpace.createCodeSpace()))

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.centreIn(
  context: CIContext,
  transfer: HdrTransfer,
): FloatArray =
  centreIn(
    context,
    checkNotNull(
      CGColorSpaceCreateWithName(
        when (transfer) {
          HdrTransfer.Pq -> kCGColorSpaceITUR_2100_PQ
          HdrTransfer.Hlg -> kCGColorSpaceITUR_2100_HLG
        },
      ),
    ),
  )

@OptIn(ExperimentalForeignApi::class)
private fun CIImage.centreIn(
  context: CIContext,
  space: CGColorSpaceRef,
): FloatArray =
  memScoped {
    val size = pixelSize()
    val rowFloats = size.width * CHANNELS
    val bitmap = allocArray<FloatVar>(rowFloats * size.height)
    context.render(
      image = this@centreIn,
      toBitmap = bitmap,
      rowBytes = (rowFloats * Float.SIZE_BYTES).toLong(),
      bounds = extent,
      format = kCIFormatRGBAf,
      colorSpace = space,
    )
    CGColorSpaceRelease(space)
    val centre = size.height / 2 * rowFloats + size.width / 2 * CHANNELS
    FloatArray(CHANNELS) { bitmap[centre + it] }
  }

internal fun Int.hex(): String = "0x${toUInt().toString(HEX)}"

private const val CHANNELS = 4
private const val ALPHA = 3
private const val ALPHA_SHIFT = 24
private const val MAX_CODE = 255f
private const val HEX = 16

internal const val SDR_TOLERANCE = 0.1f

internal const val HDR_TOLERANCE = 1
private const val ALPHA_TOLERANCE = 1f / MAX_CODE
