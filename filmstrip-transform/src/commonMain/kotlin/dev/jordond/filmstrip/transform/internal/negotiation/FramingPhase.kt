package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.geometry.effectiveHeight
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.geometry.MeasuredFrame
import dev.jordond.filmstrip.transform.internal.geometry.frameAfter
import dev.jordond.filmstrip.transform.internal.geometry.measuredThrough
import kotlin.math.roundToInt

internal fun framingOf(
  edit: Composition,
  ask: Ask,
): Phase<Framing> {
  val primary = edit.tracks.first()
  val firstClip = primary.clips.first()
  val frameClip = frameClipOf(primary, ask.infos)
  val firstVideo =
    ask.infos.getValue(frameClip.source).video
      ?: return Phase.Refused(invalid(CompositionProblem.NoPrimaryVideo, NO_PRIMARY_VIDEO, trackIndex = 0))
  val inputFrame = checkNotNull(frameOf(edit, ask.infos))

  val compositionGeometry = edit.effects.filter { it.stage == EffectStage.Geometry }
  val natural = measuredThrough(inputFrame, listOf(compositionGeometry))
  val framedByStill = frameClip.source.heldFor != null
  val heightPx =
    effectiveHeight(
      ask.spec.heightPx,
      natural.size.height,
      framedByStill || edit.frame is OutputFrame.Fixed,
    )

  return Phase.Next(
    Framing(
      firstClip = firstClip,
      firstVideo = firstVideo,
      framedByStill = framedByStill,
      compositionGeometry = compositionGeometry,
      compositionInputSize = inputFrame.size,
      natural = natural,
      heightPx = heightPx,
      requested = atHeight(natural, heightPx),
    ),
  )
}

internal fun frameOf(
  edit: Composition,
  infos: Map<MediaSource, MediaInfo>,
): MeasuredFrame? =
  when (val frame = edit.frame) {
    is OutputFrame.Fixed -> MeasuredFrame(frame.size)
    is OutputFrame.Aspect -> autoFrameOf(edit, infos)?.let { frameAfter(Crop(frame.aspect, Fit.Contain), it) }
    OutputFrame.Auto -> autoFrameOf(edit, infos)
  }

private fun autoFrameOf(
  edit: Composition,
  infos: Map<MediaSource, MediaInfo>,
): MeasuredFrame? {
  val primary = edit.tracks.first()
  val frameClip = frameClipOf(primary, infos).takeUnless { it.source is MediaSource.Solid } ?: return null
  val video = infos.getValue(frameClip.source).video ?: return null
  return measuredThrough(MeasuredFrame(video.displaySize), listOf(frameClip.effects + primary.effects))
}

private fun frameClipOf(
  primary: Track,
  infos: Map<MediaSource, MediaInfo>,
): Clip {
  val firstClip = primary.clips.first()
  return firstClip.takeUnless { it.source.heldFor != null }
    ?: primary.clips.firstOrNull { carriesVideo(it, infos) }
    ?: primary.clips.firstOrNull { it.source !is MediaSource.Solid }
    ?: firstClip
}

private fun atHeight(
  frame: MeasuredFrame,
  heightPx: Int?,
): MeasuredFrame =
  if (heightPx != null && frame.size.height > 0) {
    MeasuredFrame(Size((heightPx * frame.aspect).roundToInt().coerceAtLeast(1), heightPx), frame.aspect)
  } else {
    frame
  }

private fun carriesVideo(
  clip: Clip,
  infos: Map<MediaSource, MediaInfo>,
): Boolean = clip.source.heldFor == null && infos.getValue(clip.source).video != null
