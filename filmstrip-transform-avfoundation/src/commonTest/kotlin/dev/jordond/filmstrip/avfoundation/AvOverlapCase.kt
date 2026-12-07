package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.tracksWithMediaType
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalForeignApi::class)
abstract class AvOverlapCase : AvCompositionCase() {
  internal class Rolled(
    val length: Int,
    val at: Int,
    val lane: Int,
    val still: ResolvedClip? = null,
    val transitionIn: ResolvedTransition? = null,
    val transitionOut: ResolvedTransition? = null,
  )

  internal fun overlapped(
    vararg rolled: Rolled,
    looping: Boolean = false,
    duration: Duration? = null,
    path: String = fixture("apple_export_a.mp4"),
    layer: ResolvedTrack? = null,
  ): ResolvedComposition {
    val first = path
    val clips =
      rolled.map { it ->
        val base = it.still ?: clip(first, Size(640, 360), Duration.ZERO, it.length.milliseconds)
        base.rolled(it)
      }
    val end = clips.maxOf { it.span.end() }
    val base = resolvedComposition(clips.take(1), end)
    return ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            TrackContent.AudioAndVideo,
            looping = looping,
            start = Duration.ZERO,
            clips = clips,
            layer = null,
          ),
        ) + listOfNotNull(layer),
      compositionEffects = base.compositionEffects,
      output = base.output,
      layoutSize = base.layoutSize,
      fill = base.fill,
      duration = duration ?: end,
      hdr = base.hdr,
      hdrTransfer = base.hdrTransfer,
      path = base.path,
      audio = base.audio,
      adjustments = base.adjustments,
    )
  }

  internal fun layerTrack(
    layer: ResolvedLayer = ResolvedLayer(NormalizedRect(0.5f, 0f, 1f, 0.5f), 0.5f),
    at: Int = LAYER_AT,
  ): ResolvedTrack {
    val clip = clip(fixture("apple_export_b.mp4"), Size(640, 360), Duration.ZERO, LAYER_LENGTH.milliseconds)
    return ResolvedTrack(
      TrackContent.Video,
      looping = false,
      start = at.milliseconds,
      clips = listOf(clip.rolled(Rolled(LAYER_LENGTH, at, 0))),
      layer = layer,
    )
  }

  internal fun ResolvedClip.rolled(rolled: Rolled): ResolvedClip =
    ResolvedClip(
      source = source,
      info = info,
      start = start,
      end = end,
      effects = effects,
      gain = gain,
      startsAtKeyFrame = startsAtKeyFrame,
      span = TimeRange.of(rolled.at.milliseconds, rolled.at.milliseconds + sourceDuration),
      sourceIndex = sourceIndex,
      lane = rolled.lane,
      placement = placement,
      canvasEffectIndices = canvasEffectIndices,
      speed = speed,
      audioTrack = audioTrack,
      transitionIn = rolled.transitionIn,
      transitionOut = rolled.transitionOut,
    )

  internal fun Int.laid(): Duration = milliseconds.asLaid()

  internal fun AvComposition.videoTracks(): List<AVAssetTrack> =
    composition.tracksWithMediaType(AVMediaTypeVideo).filterIsInstance<AVAssetTrack>()

  internal companion object {
    const val LAYER_AT = 300
    const val LAYER_LENGTH = 500
  }
}
