package dev.jordond.filmstrip.iosharness

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretObjCPointer
import kotlinx.cinterop.objcPtr
import platform.AVFoundation.AVAsynchronousCIImageFilteringRequest
import platform.CoreImage.CIImage

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual fun AVAsynchronousCIImageFilteringRequest.sourceFrame(): CIImage =
  interpretObjCPointer(sourceImage.objcPtr())

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual fun AVAsynchronousCIImageFilteringRequest.finishWithFrame(image: CIImage) {
  finishWithImage(interpretObjCPointer(image.objcPtr()), context = null)
}
