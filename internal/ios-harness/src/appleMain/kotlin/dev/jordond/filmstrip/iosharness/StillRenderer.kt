package dev.jordond.filmstrip.iosharness

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGAffineTransformMakeRotation
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIContext
import platform.CoreImage.CIFilter
import platform.CoreImage.CIImage
import platform.CoreImage.createCGImage
import platform.CoreImage.filterWithName
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelBufferLock_ReadOnly
import platform.Foundation.setValue
import platform.Metal.MTLCreateSystemDefaultDevice
import platform.QuartzCore.CATransaction
import kotlin.math.PI

@OptIn(ExperimentalForeignApi::class)
class PreviewChain(
  private val overlayImage: CIImage,
  private val cropAspect: Double = NINE_BY_SIXTEEN,
  private val rotationDegrees: Double = 90.0,
) {
  fun apply(
    source: CIImage,
    placement: OverlayPlacement,
  ): CIImage {
    val cropped = crop(source)
    val rotated =
      cropped
        .imageByApplyingTransform(CGAffineTransformMakeRotation(rotationDegrees * PI / 180.0))
        .toOrigin()
    return composite(rotated, placement).toOrigin()
  }

  private fun CIImage.toOrigin(): CIImage =
    extent.useContents {
      this@toOrigin.imageByApplyingTransform(
        platform.CoreGraphics.CGAffineTransformMakeTranslation(-origin.x, -origin.y),
      )
    }

  private fun crop(source: CIImage): CIImage =
    source.extent.useContents {
      val targetWidth = size.height * cropAspect
      val width = minOf(size.width, targetWidth)
      val inset = (size.width - width) / 2.0
      source.imageByCroppingToRect(
        CGRectMake(origin.x + inset, origin.y, width, size.height),
      )
    }

  private fun composite(
    background: CIImage,
    placement: OverlayPlacement,
  ): CIImage {
    val positioned =
      background.extent.useContents {
        val centreX = origin.x + size.width * (placement.x + 1.0) / 2.0
        val centreY = origin.y + size.height * (placement.y + 1.0) / 2.0
        overlayImage.extent.useContents {
          overlayImage.imageByApplyingTransform(
            platform.CoreGraphics.CGAffineTransformMakeTranslation(
              centreX - size.width / 2.0,
              centreY - size.height / 2.0,
            ),
          )
        }
      }

    val filter = CIFilter.filterWithName("CISourceOverCompositing") ?: return background
    filter.setValue(positioned, forKey = "inputImage")
    filter.setValue(background, forKey = "inputBackgroundImage")
    return filter.outputImage ?: background
  }

  private companion object {
    const val NINE_BY_SIXTEEN = 9.0 / 16.0
  }
}

@OptIn(ExperimentalForeignApi::class)
class IosStillRenderer(
  sourceBuffer: CVPixelBufferRef,
  private val chain: PreviewChain,
) {
  private val device = MTLCreateSystemDefaultDevice()

  @Suppress("UNCHECKED_CAST")
  private val context: CIContext =
    device
      ?.let { CIContext.contextWithMTLDevice(it as objcnames.protocols.MTLDeviceProtocol) }
      ?: CIContext.contextWithOptions(null)

  private val source: CIImage = CIImage.imageWithCVPixelBuffer(sourceBuffer)

  fun redraw(
    placement: OverlayPlacement,
    target: CVPixelBufferRef,
    awaitCompletion: Boolean = false,
  ) {
    val output = chain.apply(source, placement)
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    context.render(output, toCVPixelBuffer = target)
    CATransaction.commit()

    if (awaitCompletion) {
      CVPixelBufferLockBaseAddress(target, kCVPixelBufferLock_ReadOnly)
      CVPixelBufferUnlockBaseAddress(target, kCVPixelBufferLock_ReadOnly)
    }
  }

  fun renderToCGImage(placement: OverlayPlacement): platform.CoreGraphics.CGImageRef? {
    val output = chain.apply(source, placement)
    return context.createCGImage(output, fromRect = output.extent)
  }
}
