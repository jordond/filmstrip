package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.clipOffsetsOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.overlapsOf
import dev.jordond.filmstrip.edit.sourceTimeAfter
import dev.jordond.filmstrip.edit.steadyFactorOf
import dev.jordond.filmstrip.edit.stillHold
import dev.jordond.filmstrip.edit.transitionLeadOf
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.clipAudioTrackOf
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.media.solidMediaInfoOf
import dev.jordond.filmstrip.transform.internal.LaidPass
import dev.jordond.filmstrip.transform.internal.MAX_LAID_PASSES
import dev.jordond.filmstrip.transform.internal.geometry.layerPlacementOf
import dev.jordond.filmstrip.transform.internal.geometry.layerSolidSizeOf
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import dev.jordond.filmstrip.transform.internal.passCountCovering
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.resolve.NO_MOTION_BLUR
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.resolve.clipShutterOf
import dev.jordond.filmstrip.transform.internal.resolve.curveOver
import dev.jordond.filmstrip.transform.internal.resolve.fadeEnvelope
import dev.jordond.filmstrip.transform.internal.resolve.isValidOver
import dev.jordond.filmstrip.transform.internal.resolve.resolvedAudioTrackOf
import dev.jordond.filmstrip.transform.internal.resolve.shutterAskersOf
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import kotlin.time.Duration

internal class LaidTrack(
  val track: ResolvedTrack,
  val lowered: List<LoweredEffect>,
  val loweredAudio: List<LoweredAudioEffect>,
  val degraded: List<Pair<EffectId, String>>,
)

internal class TrackLayer(
  private val lowering: StageLowering,
  private val infos: Map<MediaSource, MediaInfo>,
  private val target: LoweringTarget,
  private val layoutFrame: Size,
  private val compositionGeometry: List<EffectSpec>,
  private val naturalSize: Size,
  private val solidSize: Size,
  private val compositionGain: Float,
  private val startsAtKeyFrame: Boolean,
  private val audioLowering: AudioEffectLowering,
  private val gapColour: ArgbColor,
  private val isHeard: (Track, Clip) -> Boolean,
  private val isPlain: (Track, Clip) -> Boolean,
  private val compositionEffects: List<EffectSpec> = emptyList(),
) {
  private fun laidInfoOf(
    source: MediaSource,
    layer: ResolvedLayer?,
  ): MediaInfo =
    when {
      source !is MediaSource.Solid -> infos.getValue(source)
      layer != null -> solidMediaInfoOf(source, layerSolidSizeOf(layer.rect, naturalSize))
      else -> solidMediaInfoOf(source, solidSize)
    }

  fun lay(
    track: Track,
    windows: List<LaidWindow>,
    runLength: Duration,
    layer: ResolvedLayer?,
  ): LaidTrack {
    val lengths = windows.map { it.length }
    val overlaps = overlapsOf(track.clips.map { it.transitionIn }, track.looping)
    val passes = passesCovering(lengths, overlaps, runLength)
    val lowered = mutableListOf<LoweredEffect>()
    val loweredAudio = mutableListOf<LoweredAudioEffect>()
    val degraded = mutableListOf<Pair<EffectId, String>>()
    val heard = track.clips.map { isHeard(track, it) }
    val trackCurve =
      track.audio.curveOver(runLength) * fadeEnvelope(track.fadeIn, track.fadeOut).curveOver(runLength)

    val framing = compositionGeometry.takeIf { layer == null }
    val edger =
      TransitionEdger(
        track,
        lengths,
        passes,
        target.frameRate,
        gapColour,
        track.clips.map { isPlain(track, it) },
        layer != null,
      )
    var previous: ResolvedClip? = null
    var lane = 0
    val clips =
      passes.mapIndexedNotNull { position, pass ->
        if (!edger.isLaid(position)) return@mapIndexedNotNull null
        val edges = edger.edgesOf(position)
        if (previous != null && edges.into?.partner is TransitionPartner.Clip) lane = 1 - lane
        val shrink = edger.shrinkOf(position)
        val laidLength = edger.laidLengthOf(position)
        val clip = track.clips[pass.index]
        val info = laidInfoOf(clip.source, layer)
        val window = windows[pass.index]
        val full = lengths[pass.index]
        val from =
          if (shrink.atStart >
            Duration.ZERO
          ) {
            sourceTimeAfter(window.from, shrink.atStart, window.speed)
          } else {
            window.from
          }
        val covered = edger.coveredOf(position)
        val end = if (covered < full) sourceTimeAfter(window.from, covered, window.speed) else window.to
        val opens = track.start + pass.offset + shrink.atStart
        val span = TimeRange.of(opens, opens + laidLength)
        val stages = listOfNotNull(clip.effects + track.effects, framing)
        val effects =
          lowering.lowerStages(
            stages = stages,
            inputSize = info.video?.displaySize ?: target.outputSize,
            layoutSize = info.video?.displaySize ?: layoutFrame,
            span = span,
            target = target,
            storedSize = info.video?.let(::storedSizeOf) ?: target.outputSize,
            sourceHasAlpha = info.video?.hasAlpha == true,
          )
        lowered += effects
        val sourceSize = info.video?.displaySize ?: target.outputSize
        val placement =
          if (layer == null) {
            placementOf(sourceSize, stages, naturalSize)
          } else {
            layerPlacementOf(sourceSize, stages, layer.rect, naturalSize)
          }
        val resolved = effects.mapNotNull { it.resolvedEffect }
        val audioEffects =
          if (heard[pass.index]) audioLowering.lower(clip.audioEffects + track.audioEffects, span) else emptyList()
        loweredAudio += audioEffects
        val clipCurve =
          (clip.audio.curveOver(full) * fadeEnvelope(clip.fadeIn, clip.fadeOut).curveOver(full))
            .let { curve -> if (laidLength < full) curve.window(shrink.atStart, laidLength) else curve }
        ResolvedClip(
          source = clip.source,
          info = info,
          start = from,
          end = end,
          effects = resolved,
          gain =
            (
              clipCurve *
                trackCurve.window(pass.offset + shrink.atStart, laidLength) *
                ResolvedGain.constant(compositionGain, Duration.ZERO, laidLength)
            ).rampedBy(edges.ramps, laidLength),
          startsAtKeyFrame = startsAtKeyFrame,
          span = span,
          sourceIndex = pass.index,
          lane = lane,
          placement = placement,
          canvasEffectIndices = placement.canvases.map { canvasEffectIndexOf(it.chainIndex, effects, resolved) },
          speed = speedStepsOf(window.speed, from, end, target.frameRate),
          audioTrack = resolvedAudioTrackOf(clipAudioTrackOf(clip, info), info),
          audioEffects = audioEffects.mapNotNull { it.resolvedEffect },
          runStart =
            previous
              ?.takeIf {
                it.span.endExclusive == span.start &&
                  it.endsWhereOpens(clip.source, from, window.speed, end)
              }?.runStart
              ?: from,
          transitionIn = edges.into,
          transitionOut = edges.out,
          shutter = shutterOf(clip, info, track, degraded),
        ).also { previous = it }
      }

    return LaidTrack(
      track =
        ResolvedTrack(
          content = track.content,
          looping = track.looping,
          start = track.start,
          clips = clips,
          layer = layer,
        ),
      lowered = lowered,
      loweredAudio = loweredAudio,
      degraded = degraded,
    )
  }

  private fun shutterOf(
    clip: Clip,
    info: MediaInfo,
    track: Track,
    degraded: MutableList<Pair<EffectId, String>>,
  ): Duration? {
    val effects = clip.effects + track.effects + compositionEffects
    val shutter = clipShutterOf(clip, info, track.content, effects) ?: return null
    if (target.capabilities.has(RenderFeature.MotionBlur)) return shutter
    shutterAskersOf(effects).forEach { degraded += it to NO_MOTION_BLUR }
    return null
  }
}

private fun ResolvedClip.endsWhereOpens(
  source: MediaSource,
  start: Duration,
  speed: ClipSpeed,
  nextEnd: Duration,
): Boolean {
  val factor = steadyFactorOf(speed, start, nextEnd)
  return this.source == source && end == start && factor != null && this.speed.constantFactor == factor
}

internal fun LaidPass.spanFrom(trackStart: Duration): TimeRange =
  TimeRange.of(trackStart + offset, trackStart + offset + length)

internal fun trackRefusal(
  trackIndex: Int,
  track: Track,
  lengths: List<Duration>,
  runLength: Duration,
): FilmstripError? {
  track.clips.forEachIndexed { index, clip ->
    if (!clip.audio.isValidOver(lengths[index])) {
      return invalid(CompositionProblem.LevelOutsideSpan, CLIP_LEVEL, trackIndex, index)
    }
    if (!fadesFit(clip.fadeIn, clip.fadeOut, lengths[index])) {
      return invalid(CompositionProblem.FadesOverlap, CLIP_FADE, trackIndex, index)
    }
  }
  transitionRefusal(trackIndex, track, lengths)?.let { return it }
  val overlaps = overlapsOf(track.clips.map { it.transitionIn }, track.looping)
  if (passCountCovering(lengths, overlaps, runLength) > MAX_LAID_PASSES) {
    return invalid(CompositionProblem.TooManyLoopPasses, tooManyPasses(trackIndex), trackIndex)
  }
  if (!track.audio.isValidOver(runLength)) return invalid(CompositionProblem.LevelOutsideSpan, TRACK_LEVEL, trackIndex)
  if (!fadesFit(track.fadeIn, track.fadeOut, runLength)) {
    return invalid(CompositionProblem.FadesOverlap, TRACK_FADE, trackIndex)
  }
  return null
}

private fun transitionRefusal(
  trackIndex: Int,
  track: Track,
  lengths: List<Duration>,
): FilmstripError? {
  val last = track.clips.lastIndex
  track.clips.forEachIndexed { index, clip ->
    if (clip.transitionOut != null && (track.looping || index != last)) {
      return invalid(CompositionProblem.TransitionOutNotLast, TRANSITION_OUT_NOT_LAST, trackIndex, index)
    }
  }
  track.clips.forEachIndexed { index, clip ->
    val tail =
      when {
        index < last -> transitionLeadOf(track.clips[index + 1].transitionIn)
        track.looping -> transitionLeadOf(track.clips.first().transitionIn)
        else -> transitionLeadOf(clip.transitionOut)
      }
    if (transitionLeadOf(clip.transitionIn) + tail > lengths[index]) {
      return invalid(CompositionProblem.TransitionsOverlap, TRANSITIONS_OVERLAP, trackIndex, index)
    }
  }
  return null
}

internal class LaidWindow(
  val from: Duration,
  val to: Duration,
  val length: Duration,
  val speed: ClipSpeed,
)

internal class LaidWindows(
  val tracks: List<List<LaidWindow>>,
  val duration: Duration,
)

internal inline fun laidWindows(
  edit: Composition,
  ask: Ask,
  openAt: Duration? = null,
  onNothing: (trackIndex: Int, clipIndex: Int, clip: Clip) -> Nothing,
): LaidWindows {
  val tracks =
    edit.tracks.mapIndexed { trackIndex, track ->
      track.clips.mapIndexed { clipIndex, clip ->
        laidWindowOf(clip, ask.infos.getValue(clip.source), openAt) ?: onNothing(trackIndex, clipIndex, clip)
      }
    }
  val duration =
    edit.tracks
      .withIndex()
      .filterNot { (_, track) -> track.looping }
      .maxOf { (index, track) ->
        val lengths = tracks[index].map { it.length }
        val offsets = clipOffsetsOf(lengths, overlapsOf(track.clips.map { it.transitionIn }, false))
        track.start + (offsets.lastOrNull()?.plus(lengths.last()) ?: Duration.ZERO)
      }
  return LaidWindows(tracks, duration)
}

internal fun laidWindowOf(
  clip: Clip,
  info: MediaInfo,
  openAt: Duration? = null,
): LaidWindow? {
  val (from, to) = trimWindow(clip, info, openAt) ?: return null
  val speed = if (clip.source.heldFor != null) ClipSpeed.Normal else clip.speed
  val length = outputLengthOf(from, to, speed)
  return if (length <= Duration.ZERO) null else LaidWindow(from, to, length, speed)
}

internal fun trimWindow(
  clip: Clip,
  info: MediaInfo,
  openAt: Duration? = null,
): Pair<Duration, Duration>? {
  if (clip.source.heldFor != null) {
    val hold = stillHold(info.duration, clip.trim)
    return if (hold <= Duration.ZERO) null else Duration.ZERO to hold
  }
  val start = openAt ?: clip.trim?.start ?: Duration.ZERO
  val end = (clip.trim?.endExclusive ?: info.duration).coerceAtMost(info.duration)
  return if (end <= start) null else start to end
}

private fun fadesFit(
  fadeIn: Duration,
  fadeOut: Duration,
  length: Duration,
): Boolean = fadeIn + fadeOut <= length

private fun tooManyPasses(trackIndex: Int): String =
  "The track at index $trackIndex lays more than $MAX_LAID_PASSES passes, which is the most one track may " +
    "lay. A looping track repeats until the composition ends, so a short clip under a long composition asks " +
    "for a pass per repeat. A track laid once lays one pass per clip."

private const val TRACK_LEVEL =
  "A track's audio envelope has points that fall outside the track or run backwards."

private const val CLIP_LEVEL =
  "A clip's audio envelope has points that fall outside the clip or run backwards."

private const val TRACK_FADE =
  "A track's fade in and fade out together run longer than the track, so the two ramps would cross."

private const val TRANSITIONS_OVERLAP =
  "The transition into this clip and the one out of it together run longer than the clip, so they would meet."

private const val TRANSITION_OUT_NOT_LAST =
  "A transition out belongs on the last clip of a track that plays once. Another clip follows this one, so give " +
    "the clip after it a transition in instead."

private const val CLIP_FADE =
  "A clip's fade in and fade out together run longer than the clip, so the two ramps would cross."

private fun canvasEffectIndexOf(
  chainIndex: Int,
  lowered: List<LoweredEffect>,
  resolved: List<ResolvedEffect>,
): Int {
  var seen = 0
  val crop =
    checkNotNull(lowered.firstOrNull { (seen + it.sources.size > chainIndex).also { _ -> seen += it.sources.size } }) {
      "A clip's canvas is made by effect $chainIndex of its chain, which lowered only $seen effects."
    }
  return crop.resolvedEffect?.let { effect -> resolved.indexOfFirst { it === effect } } ?: -1
}
