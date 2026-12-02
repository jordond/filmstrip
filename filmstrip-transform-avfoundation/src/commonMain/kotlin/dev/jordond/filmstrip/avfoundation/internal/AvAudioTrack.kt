package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import platform.AVFoundation.AVAsset
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.tracksWithMediaType

internal fun AVAsset.audioTrackOf(clip: ResolvedClip): AVAssetTrack? {
  val chosen = clip.audioTrack ?: return null
  return tracksWithMediaType(AVMediaTypeAudio)
    .filterIsInstance<AVAssetTrack>()
    .getOrNull(chosen.ordinal)
}
