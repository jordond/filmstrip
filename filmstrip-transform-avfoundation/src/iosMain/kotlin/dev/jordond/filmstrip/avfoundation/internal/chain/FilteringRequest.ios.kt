package dev.jordond.filmstrip.avfoundation.internal.chain

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretObjCPointer
import kotlinx.cinterop.objcPtr
import platform.AVFoundation.AVAsynchronousCIImageFilteringRequest
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual fun AVAsynchronousCIImageFilteringRequest.sourceFrame(): CIImage =
  interpretObjCPointer(sourceImage.objcPtr())

@OptIn(ExperimentalForeignApi::class)
internal actual fun AVAsynchronousCIImageFilteringRequest.finish(
  image: CIImage,
  context: CIContext?,
) {
  finishWithImage(
    image as objcnames.classes.CIImage,
    context as objcnames.classes.CIContext?,
  )
}
