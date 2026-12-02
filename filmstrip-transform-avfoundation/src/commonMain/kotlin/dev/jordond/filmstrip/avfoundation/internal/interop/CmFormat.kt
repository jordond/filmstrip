package dev.jordond.filmstrip.avfoundation.internal.interop

import dev.jordond.filmstrip.internal.copyFormatDescription
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVAssetTrack
import platform.CoreMedia.CMFormatDescriptionRef

@OptIn(ExperimentalForeignApi::class)
internal fun List<*>.copyFormatHint(): CMFormatDescriptionRef? =
  (firstOrNull() as? AVAssetTrack)?.copyFormatDescription()
