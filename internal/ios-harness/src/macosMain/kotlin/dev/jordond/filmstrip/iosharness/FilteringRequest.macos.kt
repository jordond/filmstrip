package dev.jordond.filmstrip.iosharness

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVAsynchronousCIImageFilteringRequest
import platform.CoreImage.CIImage

@OptIn(ExperimentalForeignApi::class)
internal actual fun AVAsynchronousCIImageFilteringRequest.sourceFrame(): CIImage = sourceImage

@OptIn(ExperimentalForeignApi::class)
internal actual fun AVAsynchronousCIImageFilteringRequest.finishWithFrame(image: CIImage) {
  finishWithImage(image, context = null)
}
