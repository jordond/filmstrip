package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.player.contract.CONTRACT_TIMEOUT
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.test.DEFAULT_MIN_PSNR_DB
import dev.jordond.filmstrip.test.DEFAULT_MIN_SSIM
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.compareFrames
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.AVAsset
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVAssetImageGeneratorSucceeded
import platform.AVFoundation.AVMutableVideoComposition
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVVideoColorPrimaries_ITU_R_709_2
import platform.AVFoundation.AVVideoComposition
import platform.AVFoundation.AVVideoTransferFunction_ITU_R_709_2
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_709_2
import platform.AVFoundation.setColorPrimaries
import platform.AVFoundation.setColorTransferFunction
import platform.AVFoundation.setColorYCbCrMatrix
import platform.AVFoundation.valueWithCMTime
import platform.AVFoundation.videoCompositionWithAsset
import platform.CoreGraphics.CGImageRetain
import platform.Foundation.NSURL
import platform.Foundation.NSValue
import kotlin.coroutines.resume
import kotlin.test.fail
import kotlin.time.Duration

internal suspend fun appleFixtureExportFrame(
  composition: Composition,
  position: Duration,
): TestFrame {
  if (!fixtureColorSplits()) return appleExportFrame(composition, position)

  val av = appleExportLowering(composition).toAvComposition()
  val filter = av.videoComposition ?: fail("the export lowered the fixture without a video composition")
  return av.composition.generateFrame(filter, position)
}

private suspend fun fixtureColorSplits(): Boolean {
  colorSplit?.let { return it }

  val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(appleFixtureClip()), options = null)
  val untouched = untouchedComposition(asset)
  val position = PROBE_POSITIONS.first()
  val comparison =
    compareFrames(
      expected = asset.readFrame(untouched, CLIP_LENGTH, position),
      actual = asset.generateFrame(untouched, position),
    )

  val splits = comparison.psnrDb < DEFAULT_MIN_PSNR_DB || comparison.ssim < DEFAULT_MIN_SSIM
  if (splits) {
    println(
      "AVFoundation's reader and image generator convert the fixture's color differently on this " +
        "machine ($comparison), so fixture exports are drawn through an image generator.",
    )
  }
  colorSplit = splits
  return splits
}

private var colorSplit: Boolean? = null

@OptIn(ExperimentalForeignApi::class)
private fun untouchedComposition(asset: AVAsset): AVMutableVideoComposition =
  AVMutableVideoComposition
    .videoCompositionWithAsset(asset) { request ->
      request?.finishWithImage(request.sourceImage, null)
    }.apply {
      setColorPrimaries(AVVideoColorPrimaries_ITU_R_709_2)
      setColorTransferFunction(AVVideoTransferFunction_ITU_R_709_2)
      setColorYCbCrMatrix(AVVideoYCbCrMatrix_ITU_R_709_2)
    }

@OptIn(ExperimentalForeignApi::class)
@Suppress("DEPRECATION")
internal suspend fun AVAsset.generateFrame(
  composition: AVVideoComposition,
  position: Duration,
  timeout: Duration = CONTRACT_TIMEOUT,
): TestFrame {
  val generator =
    AVAssetImageGenerator(asset = this).apply {
      videoComposition = composition
      requestedTimeToleranceBefore = Duration.ZERO.toCMTime()
      requestedTimeToleranceAfter = Duration.ZERO.toCMTime()
    }

  val (image, reason) =
    awaitStep<Pair<PlatformImage?, String?>>("the image generator to draw $position", timeout) {
      suspendCancellableCoroutine { continuation ->
        generator.generateCGImagesAsynchronouslyForTimes(
          listOf(NSValue.valueWithCMTime(position.toCMTime())),
        ) { _, image, _, result, error ->
          val drawn =
            image?.takeIf { result == AVAssetImageGeneratorSucceeded }?.let { PlatformImage(CGImageRetain(it)) }
          if (continuation.isActive) {
            continuation.resume(drawn to error?.localizedDescription)
          } else {
            drawn?.close()
          }
        }
        continuation.invokeOnCancellation { generator.cancelAllCGImageGeneration() }
      }
    }

  val frame = image ?: fail("the generator drew nothing at $position: ${reason ?: "no reason given"}")
  return frame.use { TestFrame(it.toRgba8888(), Size(it.widthPx, it.heightPx)) }
}
