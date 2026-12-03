package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.sourceTimeAfter
import dev.jordond.filmstrip.edit.steadyFactorOf
import dev.jordond.filmstrip.edit.stillHold
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.clipAudioTrackOf
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.media.solidMediaInfoOf
import dev.jordond.filmstrip.transform.internal.LaidPass
import dev.jordond.filmstrip.transform.internal.MAX_LAID_PASSES
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import dev.jordond.filmstrip.transform.internal.passCountCovering
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.curveOver
import dev.jordond.filmstrip.transform.internal.resolve.fadeEnvelope
import dev.jordond.filmstrip.transform.internal.resolve.isValidOver
import dev.jordond.filmstrip.transform.internal.resolve.resolvedAudioTrackOf
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import kotlin.time.Duration

internal class LaidTrack(
  val track: ResolvedTrack,
  val lowered: List<LoweredEffect>,
  val loweredAudio: List<LoweredAudioEffect>,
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
  private val isHeard: (Track, Clip) -> Boolean,
) {
  private fun laidInfoOf(source: MediaSource): MediaInfo =
    if (source is MediaSource.Solid) solidMediaInfoOf(source, solidSize) else infos.getValue(source)

  fun lay(
    track: Track,
    windows: List<LaidWindow>,
    runLength: Duration,
  ): LaidTrack {
    val lengths = windows.map { it.length }
    val lowered = mutableListOf<LoweredEffect>()
    val loweredAudio = mutableListOf<LoweredAudioEffect>()
    val heard = track.clips.map { isHeard(track, it) }
    val trackCurve =
      track.audio.curveOver(runLength) * fadeEnvelope(track.fadeIn, track.fadeOut).curveOver(runLength)

    var previous: ResolvedClip? = null
    val clips =
      passesCovering(lengths, runLength).map { pass ->
        val clip = track.clips[pass.index]
        val info = laidInfoOf(clip.source)
        val window = windows[pass.index]
        val from = window.from
        val full = lengths[pass.index]
        val end = if (pass.length < full) sourceTimeAfter(from, pass.length, window.speed) else window.to
        val span = pass.spanFrom(track.start)
        val effects =
          lowering.lowerStages(
            stages = listOf(clip.effects + track.effects, compositionGeometry),
            inputSize = info.video?.displaySize ?: target.outputSize,
            layoutSize = info.video?.displaySize ?: layoutFrame,
            span = span,
            target = target,
            storedSize = info.video?.let(::storedSizeOf) ?: target.outputSize,
            sourceHasAlpha = info.video?.hasAlpha == true,
          )
        lowered += effects
        val sourceSize = info.video?.displaySize ?: target.outputSize
        val placement = placementOf(sourceSize, listOf(clip.effects + track.effects, compositionGeometry), naturalSize)
        val resolved = effects.mapNotNull { it.resolvedEffect }
        val audioEffects =
          if (heard[pass.index]) audioLowering.lower(clip.audioEffects + track.audioEffects, span) else emptyList()
        loweredAudio += audioEffects
        val clipCurve =
          (clip.audio.curveOver(full) * fadeEnvelope(clip.fadeIn, clip.fadeOut).curveOver(full))
            .let { curve -> if (pass.length < full) curve.window(Duration.ZERO, pass.length) else curve }
        ResolvedClip(
          source = clip.source,
          info = info,
          start = from,
          end = end,
          effects = resolved,
          gain =
            clipCurve *
              trackCurve.window(pass.offset, pass.length) *
              ResolvedGain.constant(compositionGain, Duration.ZERO, pass.length),
          startsAtKeyFrame = startsAtKeyFrame,
          span = span,
          sourceIndex = pass.index,
          placement = placement,
          canvasEffectIndices = placement.canvases.map { canvasEffectIndexOf(it.chainIndex, effects, resolved) },
          speed = speedStepsOf(window.speed, from, end, target.frameRate),
          audioTrack = resolvedAudioTrackOf(clipAudioTrackOf(clip, info), info),
          audioEffects = audioEffects.mapNotNull { it.resolvedEffect },
          runStart = previous?.takeIf { it.endsWhereOpens(clip.source, from, window.speed, end) }?.runStart ?: from,
        ).also { previous = it }
      }

    return LaidTrack(
      track = ResolvedTrack(content = track.content, looping = track.looping, start = track.start, clips = clips),
      lowered = lowered,
      loweredAudio = loweredAudio,
    )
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
  if (passCountCovering(lengths, runLength) > MAX_LAID_PASSES) {
    return invalid(CompositionProblem.TooManyLoopPasses, tooManyPasses(trackIndex), trackIndex)
  }
  if (!track.audio.isValidOver(runLength)) return invalid(CompositionProblem.LevelOutsideSpan, TRACK_LEVEL, trackIndex)
  if (!fadesFit(track.fadeIn, track.fadeOut, runLength)) {
    return invalid(CompositionProblem.FadesOverlap, TRACK_FADE, trackIndex)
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
      .maxOf { (index, track) -> tracks[index].fold(track.start) { total, window -> total + window.length } }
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
