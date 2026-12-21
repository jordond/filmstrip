package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.effects.color.createCodeSpace
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreFoundation.CFStringRef
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.kCGColorSpaceITUR_2100_HLG
import platform.CoreGraphics.kCGColorSpaceITUR_2100_PQ
import platform.CoreImage.CIColor

@OptIn(ExperimentalForeignApi::class)
internal fun fillCIColor(
  color: ArgbColor,
  transfer: HdrTransfer?,
  alpha: Double = 1.0,
): CIColor {
  val red = color.red / 255.0
  val green = color.green / 255.0
  val blue = color.blue / 255.0
  val sdr = CIColor.colorWithRed(red, green = green, blue = blue, alpha = alpha)
  if (transfer == null) return inCodes(red, green, blue, alpha) ?: sdr

  val space = CGColorSpaceCreateWithName(transfer.colorSpaceName()) ?: return sdr
  val signal = transfer.signalFromNits(authoredHdrNits(color))

  return CIColor.colorWithRed(
    signal[0].toDouble(),
    green = signal[1].toDouble(),
    blue = signal[2].toDouble(),
    alpha = alpha,
    colorSpace = space,
  ) ?: sdr
}

@OptIn(ExperimentalForeignApi::class)
private fun inCodes(
  red: Double,
  green: Double,
  blue: Double,
  alpha: Double,
): CIColor? {
  val space = ColorSpace.Bt709.createCodeSpace() ?: return null

  try {
    return CIColor.colorWithRed(red, green = green, blue = blue, alpha = alpha, colorSpace = space)
  } finally {
    CGColorSpaceRelease(space)
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun HdrTransfer.hasColorSpace(): Boolean = CGColorSpaceCreateWithName(colorSpaceName()) != null

@OptIn(ExperimentalForeignApi::class)
internal fun HdrTransfer.colorSpaceName(): CFStringRef? =
  when (this) {
    HdrTransfer.Pq -> kCGColorSpaceITUR_2100_PQ
    HdrTransfer.Hlg -> kCGColorSpaceITUR_2100_HLG
  }
