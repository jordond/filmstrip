package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.chain.ClipSpan
import dev.jordond.filmstrip.avfoundation.internal.chain.earlierOwnsOverlap
import dev.jordond.filmstrip.avfoundation.internal.chain.laysVideoOnGrid
import dev.jordond.filmstrip.avfoundation.internal.chain.sdPrimariesKernelLimit
import dev.jordond.filmstrip.avfoundation.internal.chain.spanning
import dev.jordond.filmstrip.avfoundation.internal.chain.videoTrack
import dev.jordond.filmstrip.avfoundation.internal.composition.SdSourceColor
import dev.jordond.filmstrip.avfoundation.internal.composition.sdSourceColor
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.interop.mediaEnd
import dev.jordond.filmstrip.avfoundation.internal.still.stillSeed
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TIMESCALE
import dev.jordond.filmstrip.avfoundation.internal.time.ticksBetween
import dev.jordond.filmstrip.avfoundation.internal.time.timeRangeOf
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.edit.trackOf
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.copy.CopyRun
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMutableCompositionTrack
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.timeRange
import platform.AVFoundation.tracksWithMediaType
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeAdd
import platform.CoreMedia.CMTimeCompare
import platform.CoreMedia.CMTimeConvertScale
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeMaximum
import platform.CoreMedia.CMTimeMinimum
import platform.CoreMedia.CMTimeRangeFromTimeToTime
import platform.CoreMedia.CMTimeRangeGetEnd
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreMedia.CMTimeSubtract
import kotlin.time.Duration
import platform.CoreMedia.kCMTimeRoundingMethod_RoundTowardZero as RoundTowardZero

internal class AssetCache(
  private val leases: SourceLeases,
  private val bytesRoot: String = AppleScratch.defaultRoot,
  private val drawsSd: Boolean = true,
  private val stretched: StretchedAudio? = null,
  private val kernelLimit: () -> String? = { sdPrimariesKernelLimit() },
  private val readSdColor: (AVURLAsset, Int) -> SdSourceColor? = { asset, longestSide ->
    asset.sdSourceColor(longestSide)
  },
) {
  private val assets = mutableMapOf<MediaSource, AVURLAsset>()
  private val sdColors = mutableMapOf<MediaSource, SdSourceColor?>()

  fun of(source: MediaSource): AVURLAsset =
    assets.getOrPut(source) { AVURLAsset(uRL = source.toNSURL(leases, bytesRoot), options = null) }

  /**
   * The track holding [clip]'s audio already at its speed, or null when its source is laid.
   */
  fun stretchedAudioOf(clip: ResolvedClip): AVAssetTrack? = stretched?.trackOf(clip)

  /**
   * The SD colour [clip]'s frames decode with, read once per source, or null for a still or a solid, a clip with no
   * video, an HDR clip and every clip of a plan that does not draw SD colour.
   *
   * @throws AvLoweringFailure When the clip has SD primaries and this device cannot run the kernel that moves them.
   */
  fun sdColorOf(clip: ResolvedClip): SdSourceColor? {
    val video = clip.info.video
    if (!drawsSd || clip.source.heldFor != null || video == null || video.hdrTransfer != null) return null
    val color =
      if (clip.source in sdColors) {
        sdColors[clip.source]
      } else {
        readSdColor(of(clip.source), maxOf(video.displaySize.width, video.displaySize.height))
          .also { sdColors[clip.source] = it }
      }
    if (color?.primariesToBt709 !=
      null
    ) {
      kernelLimit()?.let { throw AvLoweringFailure(FilmstripError.Underlying(null, it)) }
    }
    return color
  }
}

@OptIn(ExperimentalForeignApi::class)
internal suspend fun ResolvedTrack.layOnto(
  media: AVMutableCompositionTrack,
  mediaType: String?,
  assets: AssetCache,
  frameRate: FrameRate,
  onGrid: Boolean,
  tail: LongRange = LongRange.EMPTY,
  copied: List<CopyRun>? = null,
  lane: Int? = null,
  references: AVMutableCompositionTrack? = null,
): List<Placement> {
  val video = mediaType == AVMediaTypeVideo
  val grid = frameRate.takeIf { video && onGrid }
  val copy = copied.takeIf { video && grid == null }
  if (lane == null && start > Duration.ZERO) media.insertEmptyTimeRange(timeRangeOf(Duration.ZERO, start))
  val own = if (lane == null || video) clips else clips.filter { it.lane == lane }
  val onTrack = { clip: ResolvedClip -> lane == null || clip.lane == lane }
  val holding =
    if (grid == null || tail.isEmpty()) -1 else own.indexOfLast { !outputSlotsOf(it.span, grid).isEmpty() }

  val laid = ArrayList<LaidClip>()
  own.forEachIndexed { index, clip ->
    var at = clip.span.start
    var end: Duration
    var heldFrom: Duration? = null
    var slots = LongRange.EMPTY
    if (grid == null) {
      end = at + (copy?.let { copiedRunOf(clip, it) } ?: clip.outputDuration)
    } else {
      val covered = outputSlotsOf(clip.span, grid)
      if (covered.isEmpty()) return@forEachIndexed
      val closing = if (index == holding) tail.last + 1 else covered.last + 1
      slots = covered.first until closing
      at = outputSlotTime(covered.first, grid).toCMTime().toDuration()
      end = outputSlotTime(closing, grid).toCMTime().toDuration()
      if (index == holding) heldFrom = outputSlotTime(tail.first - 1, grid)
    }
    val sdColor = if (video) assets.sdColorOf(clip) else null
    laid += LaidClip(Placement(clip = clip, start = at, end = end, heldFrom = heldFrom, sdColor = sdColor), slots)
  }

  return laid.mapIndexedNotNull { index, now ->
    val placement = now.placement
    val previous = laid.getOrNull(index - 1)?.placement
    val next = laid.getOrNull(index + 1)?.placement
    var from = placement.start
    var to = placement.end
    var slots = now.slots
    val yields = next != null && next.start < placement.end
    if (video && previous != null && previous.end > from &&
      earlierOwnsOverlap(previous.clip.isStill, placement.clip.isStill)
    ) {
      from = previous.end
    }
    if (video && yields && placement.clip.isStill) {
      to = next!!.start
      if (grid != null) slots = slots.first until laid[index + 1].slots.first
    }
    val bothVideos = video && !placement.clip.isStill && next?.clip?.isStill == false
    val silentTo = if (yields && !bothVideos) minOf(to, next!!.start) else to
    if (!onTrack(placement.clip)) return@mapIndexedNotNull null
    if (lane != null) media.fillGapTo(from)
    if (to <= from) return@mapIndexedNotNull placement
    placement.blurring(
      media.insertClip(placement, mediaType, assets, frameRate, slots, copy, from, to, silentTo, references),
    )
  }
}

internal val ResolvedTrack.overlapsVideos: Boolean
  get() =
    clips.zipWithNext().any { (earlier, later) ->
      !earlier.isStill && !later.isStill && earlier.lane != later.lane && later.span.start < earlier.span.end()
    }

internal fun ResolvedTrack.blursOn(lane: Int?): Boolean =
  clips.any { it.shutter != null && (lane == null || it.lane == lane) }

internal val ResolvedTrack.videoLanes: List<Int?>
  get() = if (overlapsVideos) listOf(0, 1) else listOf(null)

private fun TimeRange.end(): Duration = checkNotNull(endExclusive) { "A laid clip's span has an end." }

internal val ResolvedTrack.audioLanes: List<Int?>
  get() = if (clips.any { it.lane != 0 }) listOf(0, 1) else listOf(null)

@OptIn(ExperimentalForeignApi::class)
private fun AVMutableCompositionTrack.fillGapTo(time: Duration) {
  val end = CMTimeRangeGetEnd(timeRange)
  val gap = CMTimeSubtract(time.toCMTime(), end)
  if (CMTimeCompare(gap, CMTimeMake(value = 0, timescale = MEDIA_TIMESCALE)) > 0) {
    insertEmptyTimeRange(CMTimeRangeMake(start = end, duration = gap))
  }
}

private class LaidClip(
  val placement: Placement,
  val slots: LongRange,
)

private val ResolvedClip.isStill: Boolean get() = source.heldFor != null

internal fun copiedRunOf(
  clip: ResolvedClip,
  copied: List<CopyRun>,
): Duration = maxOf((copied.last().end ?: clip.info.duration) - clip.start, clip.outputDuration)

internal fun ResolvedComposition.copiedRuns(writesCopy: Boolean): List<CopyRun>? {
  val prefix = copyPrefix ?: return null
  val runs = prefix.runs
  if (writesCopy) return listOf(CopyRun(runs.first().start, runs.last().lastFrameAt, runs.last().end))
  val clip = videoTrack?.clips?.firstOrNull() ?: return prefix.shown
  val clipEnd = clip.start + clip.outputDuration
  return prefix.shown
    .filter { it.start < clipEnd }
    .map { run -> CopyRun(run.start, minOf(run.lastFrameAt, clipEnd), minOf(run.end ?: clip.info.duration, clipEnd)) }
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun AVMutableCompositionTrack.insertClip(
  placement: Placement,
  mediaType: String?,
  assets: AssetCache,
  frameRate: FrameRate,
  slots: LongRange,
  copied: List<CopyRun>?,
  from: Duration,
  to: Duration,
  silentTo: Duration,
  references: AVMutableCompositionTrack?,
): ShutterTimes? {
  val grid = frameRate.takeIf { !slots.isEmpty() }
  val clip = placement.clip
  val at = from
  val length =
    if (grid == null) {
      minOf(clip.outputDuration, to - from).toCMTime()
    } else {
      ticksBetween(at, to)
    }
  val still = clip.source.heldFor != null
  val source =
    when {
      still -> null
      mediaType == AVMediaTypeAudio -> assets.of(clip.source).audioTrackOf(clip)
      else -> assets.of(clip.source).tracksWithMediaType(mediaType).firstOrNull() as? AVAssetTrack
    }
  val stretched = if (mediaType == AVMediaTypeAudio) assets.stretchedAudioOf(clip) else null
  var shutterTimes: ShutterTimes? = null
  val inserted =
    when {
      still && mediaType == AVMediaTypeVideo -> {
        insertStill(at, to, frameRate)
        true
      }
      stretched != null -> {
        insertTimeRange(
          CMTimeRangeMake(start = Duration.ZERO.toCMTime(), duration = length),
          stretched,
          at.toCMTime(),
          null,
        )
      }
      source == null -> {
        false
      }
      grid != null -> {
        val blurred = references?.takeIf { clip.shutter != null }
        blurred?.fillGapTo(from)
        shutterTimes = insertShown(source, clip, slots, grid, blurred)
        true
      }
      copied != null -> {
        insertCopied(source, clip, at, copied)
      }
      else -> {
        insertStepped(source, clip, at, length)
      }
    }
  if (!inserted) {
    val silent = if (grid == null) minOf(clip.outputDuration, silentTo - at).toCMTime() else length
    insertEmptyTimeRange(CMTimeRangeMake(start = at.toCMTime(), duration = silent))
  }
  return shutterTimes
}

@OptIn(ExperimentalForeignApi::class)
private fun AVMutableCompositionTrack.insertCopied(
  source: AVAssetTrack,
  clip: ResolvedClip,
  at: Duration,
  copied: List<CopyRun>,
): Boolean {
  copied.forEachIndexed { index, run ->
    val laidAt = if (index == 0) at.toCMTime() else CMTimeRangeGetEnd(timeRange)
    val shown = (run.end ?: clip.info.duration) - run.start
    if (!insertTimeRange(timeRangeOf(run.start, shown), source, laidAt, null)) return false
    val holdsTo = at + (copied.getOrNull(index + 1)?.start?.minus(clip.start) ?: clip.outputDuration)
    val lastFrame = (at + run.lastFrameAt - clip.start).toCMTime()
    val laidEnd = CMTimeRangeGetEnd(timeRange)
    if (CMTimeCompare(laidEnd, holdsTo.toCMTime()) < 0) {
      scaleTimeRange(
        CMTimeRangeFromTimeToTime(lastFrame, laidEnd),
        toDuration = CMTimeSubtract(holdsTo.toCMTime(), lastFrame),
      )
    }
  }
  return true
}

@OptIn(ExperimentalForeignApi::class)
private fun AVMutableCompositionTrack.insertStepped(
  source: AVAssetTrack,
  clip: ResolvedClip,
  at: Duration,
  length: CValue<CMTime>,
): Boolean {
  val steps = clip.speed.steps
  val end = CMTimeAdd(at.toCMTime(), length)
  steps.forEachIndexed { index, step ->
    val opens = (at + step.outputFrom).toCMTime()
    val closes = if (index == steps.lastIndex) end else CMTimeMinimum((at + step.outputTo).toCMTime(), end)
    val stepLength = CMTimeSubtract(closes, opens)
    if (CMTimeCompare(stepLength, CMTimeMake(value = 1, timescale = MEDIA_TIMESCALE)) < 0) return index > 0
    if (!insertScaled(source, clip.start + step.sourceFrom, step.outputFrom + at, stepLength, step.factor)) {
      if (index == 0) return false
      insertEmptyTimeRange(CMTimeRangeMake(start = opens, duration = CMTimeSubtract(end, opens)))
      return true
    }
  }
  return true
}

@OptIn(ExperimentalForeignApi::class)
private fun AVMutableCompositionTrack.insertScaled(
  source: AVAssetTrack,
  from: Duration,
  at: Duration,
  length: CValue<CMTime>,
  speed: Double,
): Boolean {
  val atTime = at.toCMTime()
  if (speed == 1.0) {
    return insertTimeRange(CMTimeRangeMake(start = from.toCMTime(), duration = length), source, atTime, null)
  }
  val window = sourceTicksOf(length, speed)
  val available = CMTimeMinimum(window, ticksToSourceEnd(source, from))
  if (CMTimeCompare(available, CMTimeMake(value = 1, timescale = MEDIA_TIMESCALE)) < 0) return false
  if (!insertTimeRange(
      CMTimeRangeMake(start = from.toCMTime(), duration = available),
      source,
      atTime,
      null,
    )
  ) {
    return false
  }
  val played = if (CMTimeCompare(available, window) < 0) playedTicksOf(available, speed, length) else length
  scaleTimeRange(CMTimeRangeMake(start = atTime, duration = available), toDuration = played)
  if (CMTimeCompare(played, length) < 0) {
    insertEmptyTimeRange(
      CMTimeRangeMake(start = CMTimeAdd(atTime, played), duration = CMTimeSubtract(length, played)),
    )
  }
  return true
}

@OptIn(ExperimentalForeignApi::class)
private fun sourceTicksOf(
  length: CValue<CMTime>,
  speed: Double,
): CValue<CMTime> = if (speed == 1.0) length else sourceLengthOf(length.toDuration(), speed).toCMTime()

@OptIn(ExperimentalForeignApi::class)
private fun playedTicksOf(
  source: CValue<CMTime>,
  speed: Double,
  ceiling: CValue<CMTime>,
): CValue<CMTime> =
  if (speed == 1.0) {
    source
  } else {
    CMTimeMinimum(
      CMTimeMaximum(outputLengthOf(source.toDuration(), speed).toCMTime(), CMTimeMake(1, MEDIA_TIMESCALE)),
      ceiling,
    )
  }

@OptIn(ExperimentalForeignApi::class)
private fun ticksToSourceEnd(
  source: AVAssetTrack,
  from: Duration,
): CValue<CMTime> =
  CMTimeConvertScale(CMTimeSubtract(source.mediaEnd(), from.toCMTime()), MEDIA_TIMESCALE, RoundTowardZero)

@OptIn(ExperimentalForeignApi::class)
private fun AVMutableCompositionTrack.insertStill(
  at: Duration,
  end: Duration,
  frameRate: FrameRate,
) {
  val seed = stillSeed(frameRate) ?: throw AvLoweringFailure(FilmstripError.Underlying(null, NO_STILL_SEED))
  var cursor = at

  while (cursor < end) {
    val piece = minOf(end - cursor, seed.length)
    val inserted =
      insertTimeRange(
        timeRange = CMTimeRangeMake(start = Duration.ZERO.toCMTime(), duration = ticksBetween(cursor, cursor + piece)),
        ofTrack = seed.track,
        atTime = cursor.toCMTime(),
        error = null,
      )
    if (!inserted) throw AvLoweringFailure(FilmstripError.Underlying(null, NO_STILL_SEED))
    cursor += piece
  }
}

internal fun List<Placement>.toSpans(
  compositionDuration: Duration,
  outputSize: Size,
  layoutSize: Size,
  hdrTransfer: HdrTransfer?,
  previewClock: PreviewClock? = null,
  track: Int = 0,
  layer: ResolvedLayer? = null,
): List<ClipSpan> =
  mapIndexed { index, placement ->
    val video = placement.clip.info.video
    val end =
      when {
        layer != null -> placement.end
        index == lastIndex -> maxOf(compositionDuration, placement.end)
        else -> maxOf(placement.end, this[index + 1].start)
      }
    placement.clip.spanning(
      start = placement.start,
      end = end,
      rotationDegrees = video?.rotationDegrees ?: 0,
      outputSize = outputSize,
      layoutSize = layoutSize,
      hdrTransfer = hdrTransfer,
      heldFrom = placement.heldFrom,
      sdColor = placement.sdColor,
      shutterTimes = placement.shutterTimes,
      previewClock = previewClock,
      track = track,
      layer = layer,
    )
  }

internal fun ResolvedComposition.tailHeldBy(track: ResolvedTrack): LongRange =
  if (laysVideoOnGrid && track === tracks.first()) heldTail else LongRange.EMPTY

private const val NO_STILL_SEED =
  "A still needs a segment of its own on the timeline, and AVFoundation would neither write nor " +
    "accept one, so the export would run short by however long the photo was to be held."
