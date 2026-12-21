package dev.jordond.filmstrip.iosharness

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVAsynchronousCIImageFilteringRequest
import platform.CoreImage.CIImage

@OptIn(ExperimentalForeignApi::class)
internal expect fun AVAsynchronousCIImageFilteringRequest.sourceFrame(): CIImage

@OptIn(ExperimentalForeignApi::class)
internal expect fun AVAsynchronousCIImageFilteringRequest.finishWithFrame(image: CIImage)
