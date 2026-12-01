package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.carriesAudio
import dev.jordond.filmstrip.edit.carriesVideo
import dev.jordond.filmstrip.edit.isValidClipSpeed
import dev.jordond.filmstrip.effect.EffectScope
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.geometry.outputHeightRefusal
import dev.jordond.filmstrip.internal.unlisted
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import kotlin.time.Duration

/**
 * Which of the output's streams survive what the composition and the spec ask for.
 */
internal class Streams(
  val keepVideo: Boolean,
  val keepAudio: Boolean,
)

/**
 * What each scope asks for can cancel out: an audio-only output over a video-only track, or a
 * kept-audio output over a source that carries none, leaves no track to write.
 */
internal fun streamsOf(
  edit: Composition,
  spec: ExportSpec,
  infos: Map<MediaSource, MediaInfo>,
): Streams {
  val anySourceAudio = edit.tracks.any { track -> track.clips.any { infos[it.source]?.audio != null } }
  return Streams(
    keepVideo = edit.audio != AudioSpec.AudioOnly,
    keepAudio = spec.audioCodec != AudioCodec.None && edit.audio != AudioSpec.Remove && anySourceAudio,
  )
}

/**
 * The first refusal that reads only the shape of [edit] and what each source is, before anything
 * is sized or encoded, or null when there is none.
 */
internal fun structuralRefusal(
  edit: Composition,
  spec: ExportSpec,
  infos: Map<MediaSource, MediaInfo>,
  streams: Streams,
): FilmstripError? {
  val primary = edit.tracks.firstOrNull() ?: return invalid(NO_TRACKS)

  if (edit.tracks.drop(1).any { it.content.carriesVideo }) return invalid(SECOND_VIDEO_TRACK)
  if (primary.clips.isEmpty()) return invalid(PRIMARY_HAS_NO_CLIPS)
  if (!primary.content.carriesVideo) return invalid(NO_PRIMARY_VIDEO)
  if (edit.tracks.all { it.looping }) return invalid(EVERY_TRACK_LOOPS)
  if (edit.tracks.any { it.start < Duration.ZERO }) return invalid(TRACK_STARTS_EARLY)
  spec.frameRate?.let { if (it <= 0) return invalid(frameRateNotPositive(it)) }
  outputHeightRefusal(spec.heightPx)?.let { return it }
  frameRefusal(edit.frame)?.let { return it }
  if (edit.frame !is OutputFrame.Fixed && primary.clips.all { it.source is MediaSource.Solid }) {
    return invalid(SOLIDS_NEED_A_FRAME)
  }
  spec.keyFrameInterval?.let { if (it <= Duration.ZERO) return invalid(keyFrameIntervalNotPositive(it)) }
  if (spec.bitrate != null && spec.quality != null) return invalid(BITRATE_AND_QUALITY)
  if (edit.tracks.none { it.contributes(streams.keepAudio, streams.keepVideo) }) return invalid(NOTHING_TO_ENCODE)

  edit.tracks.flatMap { it.clips }.firstOrNull { !isValidClipSpeed(it.speed) }?.let { clip ->
    return invalid(clipSpeedOutOfRange(clip))
  }

  edit.tracks.flatMap { it.clips }.forEach { clip ->
    val info = infos[clip.source] ?: return FilmstripError.SourceUnreadable(clip.source.describe(), UNREADABLE)
    if (!info.isExportable) {
      return FilmstripError.SourceNotExportable("${clip.source.describe()} is protected and cannot be exported.")
    }
    (clip.source as? MediaSource.Solid)?.let { solid ->
      if (solid.duration <= Duration.ZERO) return invalid(solidDurationNotPositive(solid))
    }
    clip.audioTrack?.let { id ->
      if (info.audioTracks.none { it.id == id }) return invalid(unknownAudioTrack(clip, id, info))
    }
  }

  // A clip-only effect reads where a frame sits inside the run it is drawn over. A track effect and
  // a composition-level geometry effect are lowered by fanning onto each clip on the backends that
  // have no pass of their own to run them in, so the same declaration would draw one run on one
  // engine and a run per clip on another.
  val misplaced =
    (edit.effects + edit.tracks.flatMap { it.effects }).firstOrNull { it.scope == EffectScope.ClipOnly }
  if (misplaced != null) return FilmstripError.UnsupportedEffect(misplaced.id, CLIP_ONLY_SCOPE)

  // A looping track lays its clips down again from the top, so a clip on one holds more than one
  // slot on the timeline and there is no single run for a clip-only effect to measure against.
  val looped =
    edit.tracks
      .filter { it.looping }
      .flatMap { track -> track.clips.flatMap { it.effects } }
      .firstOrNull { it.scope == EffectScope.ClipOnly }
  if (looped != null) return FilmstripError.UnsupportedEffect(looped.id, CLIP_ONLY_LOOPING)
  return null
}

/**
 * A refusal of the composition itself, worded by [message].
 */
internal fun invalid(message: String): FilmstripError = FilmstripError.InvalidComposition(message)

/**
 * The refusal for an [OutputFrame] with a side that is not positive, or null when [frame] can be used.
 */
private fun frameRefusal(frame: OutputFrame): FilmstripError? =
  when (frame) {
    is OutputFrame.Fixed -> {
      frame.size.takeIf { it.width <= 0 || it.height <= 0 }?.let { invalid(frameSizeNotPositive(it)) }
    }
    is OutputFrame.Aspect -> {
      frame.aspect.takeIf { it.width <= 0 || it.height <= 0 }?.let { invalid(frameAspectNotPositive(it)) }
    }
    OutputFrame.Auto -> {
      null
    }
    is OutputFrame.Unlisted -> {
      unlisted()
    }
  }

internal fun frameSizeNotPositive(size: Size): String =
  "The output frame is ${size.width}x${size.height} px, and both sides of a frame have to be positive."

internal fun frameAspectNotPositive(aspect: AspectRatio): String =
  "The output frame asks for an aspect of ${aspect.width}:${aspect.height}, and both sides of an aspect have to be " +
    "positive."

internal const val SOLIDS_NEED_A_FRAME =
  "The primary track holds only solids, which have no size of their own. Give the composition an " +
    "OutputFrame.Fixed frame to say how big the output is."

internal fun solidDurationNotPositive(solid: MediaSource.Solid): String =
  "A solid is held for ${solid.duration}, and a solid has to be held for longer than zero."

internal const val NO_PRIMARY_VIDEO = "The primary track contributes no video, so there is nothing to encode."

internal const val NO_AUDIO_TO_WRITE =
  "An audio-only export needs its audio written, and this device encodes none the file can carry, so there is " +
    "nothing to write."

/**
 * Whether this track still writes something once the output's audio and video have been settled.
 */
private fun Track.contributes(
  keepAudio: Boolean,
  keepVideo: Boolean,
): Boolean = (keepVideo && content.carriesVideo) || (keepAudio && content.carriesAudio)

private fun clipSpeedOutOfRange(clip: Clip): String =
  "Clip ${clip.source.describe()} asks for a speed of ${clip.speed}, and a clip's speed has to be from " +
    "${CLIP_SPEED_RANGE.start} to ${CLIP_SPEED_RANGE.endInclusive}."

private fun unknownAudioTrack(
  clip: Clip,
  id: AudioTrackId,
  info: MediaInfo,
): String {
  val carried = info.audioTracks.joinToString { it.id.value.toString() }.ifEmpty { "none" }
  return "Clip ${clip.source.describe()} asks for audio track ${id.value}, and the source's audio tracks are $carried."
}

private fun frameRateNotPositive(rate: Int): String =
  "The export asks for $rate fps, and a frame rate has to be positive. Leave it unset to keep the source's rate."

private fun keyFrameIntervalNotPositive(interval: Duration): String =
  "The export asks for a key frame every $interval, and the interval has to be positive. Leave it unset for one " +
    "every second."

private const val BITRATE_AND_QUALITY =
  "The export names both a bitrate and a quality, and only one of them can set the rate. Leave the other unset."

private const val NO_TRACKS = "A composition needs at least one track."

private const val SECOND_VIDEO_TRACK =
  "This backend renders video from the primary track only. A second video track needs a " +
    "compositor, which has not landed here. A second audio-only track works."

private const val PRIMARY_HAS_NO_CLIPS = "The primary track has no clips."

private const val NOTHING_TO_ENCODE =
  "No track survives what the composition and the spec ask for, so the export would write a " +
    "file with no tracks in it."

private const val EVERY_TRACK_LOOPS = "Every track loops, so the composition has nothing to bound it."

private const val TRACK_STARTS_EARLY =
  "A track's start is negative, so it would begin before the composition does. A start is " +
    "measured from the start of the composition and has to be zero or later."

private const val UNREADABLE = "The source could not be read, so there is nothing to plan against."

private const val CLIP_ONLY_SCOPE =
  "This effect reads where a frame sits inside the run it is drawn over, so it belongs on a " +
    "clip. Declared on a track or on the composition it would draw one run on one engine and " +
    "a run per clip on another. Move it onto the clips it should travel across."

private const val CLIP_ONLY_LOOPING =
  "This effect reads where a frame sits inside the run it is drawn over, and a looping track " +
    "lays its clips down more than once, so there is no single run to measure against. Take " +
    "the loop off the track, or take the effect off the clip."
