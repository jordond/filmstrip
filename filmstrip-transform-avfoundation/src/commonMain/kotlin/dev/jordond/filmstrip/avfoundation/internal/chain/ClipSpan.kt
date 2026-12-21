package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.avfoundation.internal.ShutterTimes
import dev.jordond.filmstrip.avfoundation.internal.composition.SdSourceColor
import dev.jordond.filmstrip.avfoundation.internal.copiedRunOf
import dev.jordond.filmstrip.avfoundation.internal.copiedRuns
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.geometry.ClipPlacement
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.drawnRect
import kotlin.time.Duration

internal class ClipSpan(
  val start: Duration,
  val end: Duration,
  val rotationDegrees: Int,
  val attributes: Attributes,
  val effects: List<ResolvedEffect>,
  val still: MediaSource? = null,
  val heldFrom: Duration? = null,
  val placement: ClipPlacement,
  val canvasEffectIndices: List<Int>,
  val sourceTransfer: HdrTransfer? = null,
  val sdColor: SdSourceColor? = null,
  val shutter: Duration? = null,
  val shutterTimes: ShutterTimes? = null,
  val drawnRect: NormalizedRect,
  val hasAlpha: Boolean = false,
  val transitionIn: ResolvedTransition? = null,
  val transitionOut: ResolvedTransition? = null,
  val lane: Int = 0,
  val track: Int = 0,
  val layer: ResolvedLayer? = null,
) {
  fun covers(time: Duration): Boolean = time in start..<end

  fun shutterScaleAt(time: Duration): Double? = shutter?.let { shutterTimes?.scaleAt(time, it) }

  fun ownsOverlapOver(later: ClipSpan): Boolean {
    check(still != null || later.still != null) { TWO_VIDEOS_OWNED }
    return earlierOwnsOverlap(earlierIsStill = still != null, laterIsStill = later.still != null)
  }
}

internal fun earlierOwnsOverlap(
  earlierIsStill: Boolean,
  laterIsStill: Boolean,
): Boolean = !earlierIsStill && laterIsStill

internal fun List<ClipSpan>.respannedOnto(resolved: ResolvedComposition): List<ClipSpan> =
  groupBy { it.track }.flatMap { (track, spans) -> spans.respannedOnto(resolved, track) }

private fun List<ClipSpan>.respannedOnto(
  resolved: ResolvedComposition,
  track: Int,
): List<ClipSpan> {
  val drawn = resolved.tracks.getOrNull(track)
  val laid = drawn?.clips.orEmpty()
  if (laid.isEmpty()) return emptyList()
  val clips =
    if (resolved.laysVideoOnGrid) {
      val frameRate = resolved.output.frameRate
      laid.filterNot { outputSlotsOf(it.span, frameRate).isEmpty() }
    } else {
      laid
    }
  if (clips.isEmpty()) return emptyList()
  require(size == clips.size) {
    "Track $track holds $size spans and the swap lays ${clips.size} clips on it, so a span has no " +
      "clip of its own to be rebuilt from."
  }

  return mapIndexed { index, span ->
    clips[index].spanning(
      start = span.start,
      end = span.end,
      rotationDegrees = span.rotationDegrees,
      outputSize = resolved.output.size,
      layoutSize = resolved.layoutSize,
      hdrTransfer = resolved.hdrTransfer,
      heldFrom = span.heldFrom,
      sdColor = span.sdColor,
      shutterTimes = span.shutterTimes,
      previewClock = resolved.previewClock,
      track = track,
      layer = drawn?.layer,
    )
  }
}

internal fun ResolvedClip.spanning(
  start: Duration,
  end: Duration,
  rotationDegrees: Int,
  outputSize: Size,
  layoutSize: Size,
  hdrTransfer: HdrTransfer?,
  heldFrom: Duration?,
  sdColor: SdSourceColor?,
  shutterTimes: ShutterTimes? = null,
  previewClock: PreviewClock? = null,
  track: Int = 0,
  layer: ResolvedLayer? = null,
): ClipSpan {
  val video = info.video
  return ClipSpan(
    start = start,
    end = end,
    rotationDegrees = rotationDegrees,
    attributes =
      Attributes(
        inputSize = video?.displaySize ?: outputSize,
        outputSize = outputSize,
        layoutSize = video?.displaySize ?: layoutSize,
        colorSpace = if (hdrTransfer != null) ColorSpace.Bt2020 else ColorSpace.Bt709,
        hdrTransfer = hdrTransfer,
        frameRate = video?.frameRate,
        span = span,
        previewClock = previewClock,
        opaque = NormalizedRect.Full,
        storedSize = video?.displaySize ?: outputSize,
      ),
    effects = effects,
    still = source.takeIf { it.heldFor != null },
    heldFrom = heldFrom,
    placement = placement,
    canvasEffectIndices = canvasEffectIndices,
    sourceTransfer = video?.hdrTransfer,
    sdColor = sdColor,
    shutter = shutter,
    shutterTimes = shutterTimes,
    drawnRect = drawnRect,
    hasAlpha = video?.hasAlpha == true,
    transitionIn = transitionIn,
    transitionOut = transitionOut,
    lane = lane,
    track = track,
    layer = layer,
  )
}

internal val ResolvedComposition.laysVideoOnGrid: Boolean
  get() = path != ExportPath.Copy

internal fun ResolvedComposition.laysSameFramesAs(other: ResolvedComposition): Boolean {
  if (laysVideoOnGrid == other.laysVideoOnGrid) return true
  val copied = if (laysVideoOnGrid) other else this
  val frameRate = copied.output.frameRate
  return copied.videoTrack?.clips.orEmpty().all { clip ->
    val slots = outputSlotsOf(clip.span, frameRate)
    val run = copied.copiedRuns(writesCopy = false)?.let { copiedRunOf(clip, it) } ?: clip.outputDuration
    !slots.isEmpty() && clip.span.start + run <= outputSlotTime(slots.last + 1, frameRate)
  }
}

internal val ResolvedComposition.videoTrack: ResolvedTrack?
  get() =
    if (audio == AudioSpec.AudioOnly) {
      null
    } else {
      tracks.firstOrNull { it.content != TrackContent.Audio }
    }

internal val ResolvedComposition.pictureTracks: List<ResolvedTrack>
  get() = listOfNotNull(videoTrack) + tracks.filter { it.layer != null }

internal val ResolvedComposition.pictureClipDurations: List<List<Duration>>
  get() = pictureTracks.map { track -> track.clips.map { it.outputDuration } }

internal val ResolvedComposition.pictureClipLayouts: List<List<ClipLayout>>
  get() = pictureTracks.map { track -> track.clips.map { ClipLayout(it.span, it.transitionIn, it.transitionOut) } }

internal val ResolvedComposition.pictureClipBlurs: List<List<Boolean>>
  get() = pictureTracks.map { track -> track.clips.map { it.shutter != null } }

internal data class ClipLayout(
  val span: TimeRange,
  val transitionIn: ResolvedTransition?,
  val transitionOut: ResolvedTransition?,
)

internal val ResolvedComposition.hasVideoTransition: Boolean
  get() = videoTrack?.clips.orEmpty().any { it.transitionIn != null || it.transitionOut != null }

private const val TWO_VIDEOS_OWNED =
  "Two videos that overlap are both drawn and mixed, so neither owns the frame on its own."
