package dev.jordond.filmstrip.avfoundation.internal.chain

import platform.AVFoundation.AVAsynchronousCIImageFilteringRequest
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage

internal expect fun AVAsynchronousCIImageFilteringRequest.sourceFrame(): CIImage

internal expect fun AVAsynchronousCIImageFilteringRequest.finish(
  image: CIImage,
  context: CIContext?,
)
