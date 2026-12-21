package dev.jordond.filmstrip.avfoundation.internal.chain

import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGColorSpaceLinearSRGB
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIFormatRGBAf
import kotlin.math.abs
import kotlin.test.fail

internal class LinearPixels(
  val width: Int,
  val height: Int,
  private val values: FloatArray,
) {
  fun at(
    x: Int,
    y: Int,
  ): List<Float> {
    val offset = (y * width + x) * CHANNELS
    return values.slice(offset until offset + CHANNELS)
  }

  companion object {
    const val CHANNELS = 4
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.linearPixels(
  width: Int,
  height: Int,
): LinearPixels {
  val values = FloatArray(width * height * LinearPixels.CHANNELS)
  val space = CGColorSpaceCreateWithName(kCGColorSpaceLinearSRGB) ?: fail("no linear sRGB color space")
  try {
    values.usePinned { pinned ->
      CIContext().render(
        this,
        toBitmap = pinned.addressOf(0),
        rowBytes = (width * LinearPixels.CHANNELS * Float.SIZE_BYTES).toLong(),
        bounds = CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()),
        format = kCIFormatRGBAf,
        colorSpace = space,
      )
    }
  } finally {
    CGColorSpaceRelease(space)
  }
  return LinearPixels(width, height, values)
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.rect(): List<Double> = extent.useContents { listOf(origin.x, origin.y, size.width, size.height) }

internal fun assertNear(
  actual: List<Double>,
  expected: List<Double>,
  tolerance: Double = 1e-6,
) {
  withClue("expected $expected but was $actual") {
    (actual.size == expected.size && actual.zip(expected).all { (a, e) -> abs(a - e) <= tolerance }).shouldBeTrue()
  }
}

internal fun assertPixel(
  actual: List<Float>,
  expected: List<Float>,
  label: String,
  tolerance: Float = 2e-3f,
) {
  withClue("expected $label to be $expected but was $actual") {
    actual.zip(expected).all { (a, e) -> abs(a - e) <= tolerance }.shouldBeTrue()
  }
}
