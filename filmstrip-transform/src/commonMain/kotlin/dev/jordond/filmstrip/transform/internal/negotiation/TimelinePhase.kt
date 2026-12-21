package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.overlapsOf
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import dev.jordond.filmstrip.transform.internal.resolve.flatGain
import dev.jordond.filmstrip.transform.internal.runLengthOf
import kotlin.time.Duration

internal fun timelineOf(
  edit: Composition,
  ask: Ask,
  grade: Grade,
  encoding: Encoding,
  streams: Streams,
  lowering: StageLowering,
  audioLowering: AudioEffectLowering,
  naturalSize: Size,
  solidSize: Size,
): Phase<Timeline> {
  val windows =
    laidWindows(edit, ask, grade.copyOpensAt) { trackIndex, clipIndex, clip ->
      return Phase.Refused(
        invalid(
          CompositionProblem.TrimEmpty,
          "Clip ${clip.source.describe()} trims to nothing.",
          trackIndex,
          clipIndex,
        ),
      )
    }
  val duration = windows.duration

  val compositionGeometry = edit.effects.filter { it.stage == EffectStage.Geometry }
  val layer =
    TrackLayer(
      lowering = lowering,
      infos = ask.infos,
      target = encoding.target,
      layoutFrame = encoding.layoutFrame,
      compositionGeometry = compositionGeometry,
      naturalSize = naturalSize,
      solidSize = solidSize,
      compositionGain = edit.audio.flatGain(),
      gapColour = gapColourOf(edit.fill),
      startsAtKeyFrame = grade.path == ExportPath.Copy,
      audioLowering = audioLowering,
      isHeard = { track, clip -> !clipIsSilent(edit, streams, track, clip, ask) },
      isPlain = { track, clip -> foldsIntoColour(clip, track, edit) },
      compositionEffects = edit.effects,
    )
  val laid =
    edit.tracks.mapIndexed { index, track ->
      val laidWindows = windows.tracks[index]
      val lengths = laidWindows.map { it.length }
      val overlaps = overlapsOf(track.clips.map { it.transitionIn }, track.looping)
      val runLength = runLengthOf(track.looping, track.start, lengths, overlaps, duration)
      trackRefusal(index, track, lengths, runLength)?.let { return Phase.Refused(it) }
      val resolvedLayer =
        if (index > 0 && track.isLayerIn(edit, ask.infos)) {
          ResolvedLayer(layerRectOf(track.placement, naturalSize), track.placement?.opacity ?: 1f)
        } else {
          null
        }
      layer.lay(track, laidWindows, runLength, resolvedLayer)
    }

  val primary = laid.first().track
  if (primary.clips.isEmpty()) {
    return Phase.Refused(
      invalid(CompositionProblem.PrimaryTrackEmpty, PRIMARY_LAYS_NOTHING, trackIndex = 0),
    )
  }
  val primaryRun =
    TimeRange.of(
      primary.start,
      checkNotNull(
        primary.clips
          .last()
          .span.endExclusive,
      ),
    )
  val frameRate = encoding.target.frameRate
  if (streams.keepVideo && outputSlotsOf(primaryRun, frameRate).isEmpty()) {
    return Phase.Refused(
      invalid(
        CompositionProblem.PrimaryTrackEmpty,
        primaryCoversNoFrame(checkNotNull(primaryRun.duration), frameRate),
        trackIndex = 0,
      ),
    )
  }

  return Phase.Next(
    Timeline(
      duration,
      laid.map { it.track },
      laid.flatMap { it.lowered },
      laid.flatMap { it.loweredAudio },
      laid.flatMap { it.degraded },
    ),
  )
}

private const val PRIMARY_LAYS_NOTHING = "The primary track starts at or after the composition ends."

private fun primaryCoversNoFrame(
  run: Duration,
  frameRate: FrameRate,
): String =
  "The primary track's video runs $run, starting and ending on the same output frame at $frameRate, so " +
    "it covers none."
