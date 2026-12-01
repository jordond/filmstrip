package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.carriesAudio
import dev.jordond.filmstrip.edit.carriesVideo
import dev.jordond.filmstrip.effect.EffectScope
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe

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
  val primary = edit.tracks.firstOrNull() ?: return invalid(CompositionProblem.NoTracks, NO_TRACKS)

  edit.tracks.withIndex().drop(1).firstOrNull { it.value.content.carriesVideo }?.let {
    return invalid(CompositionProblem.VideoOffPrimaryTrack, SECOND_VIDEO_TRACK, trackIndex = it.index)
  }
  if (primary.clips.isEmpty()) {
    return invalid(
      CompositionProblem.PrimaryTrackEmpty,
      PRIMARY_HAS_NO_CLIPS,
      trackIndex = 0,
    )
  }
  if (!primary.content.carriesVideo) return invalid(CompositionProblem.NoPrimaryVideo, NO_PRIMARY_VIDEO, trackIndex = 0)
  if (edit.tracks.all { it.looping }) return invalid(CompositionProblem.EveryTrackLoops, EVERY_TRACK_LOOPS)
  if (edit.frame !is OutputFrame.Fixed && primary.clips.all { it.source is MediaSource.Solid }) {
    return invalid(CompositionProblem.FrameNeeded, SOLIDS_NEED_A_FRAME, trackIndex = 0)
  }
  if (spec.bitrate != null && spec.quality != null) {
    return invalid(CompositionProblem.SpecConflict, BITRATE_AND_QUALITY)
  }
  if (edit.tracks.none { it.contributes(streams.keepAudio, streams.keepVideo) }) {
    return invalid(CompositionProblem.NothingToEncode, NOTHING_TO_ENCODE)
  }

  edit.tracks.forEachIndexed { trackIndex, track ->
    track.clips.forEachIndexed { clipIndex, clip ->
      val info = infos[clip.source] ?: return FilmstripError.SourceUnreadable(clip.source.describe(), UNREADABLE)
      if (!info.isExportable) {
        return FilmstripError.SourceNotExportable("${clip.source.describe()} is protected and cannot be exported.")
      }
      clip.audioTrack?.let { id ->
        if (info.audioTracks.none { it.id == id }) {
          return invalid(CompositionProblem.UnknownAudioTrack, unknownAudioTrack(clip, id, info), trackIndex, clipIndex)
        }
      }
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
 * A refusal of the composition itself for [problem], worded by [message], on the track and clip it names.
 */
internal fun invalid(
  problem: CompositionProblem,
  message: String,
  trackIndex: Int? = null,
  clipIndex: Int? = null,
): FilmstripError = FilmstripError.InvalidComposition(problem, message, trackIndex, clipIndex)

internal const val SOLIDS_NEED_A_FRAME =
  "The primary track holds only solids, which have no size of their own. Give the composition an " +
    "OutputFrame.Fixed frame to say how big the output is."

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

private fun unknownAudioTrack(
  clip: Clip,
  id: AudioTrackId,
  info: MediaInfo,
): String {
  val carried = info.audioTracks.joinToString { it.id.value.toString() }.ifEmpty { "none" }
  return "Clip ${clip.source.describe()} asks for audio track ${id.value}, and the source's audio tracks are $carried."
}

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

private const val UNREADABLE = "The source could not be read, so there is nothing to plan against."

private const val CLIP_ONLY_SCOPE =
  "This effect reads where a frame sits inside the run it is drawn over, so it belongs on a " +
    "clip. Declared on a track or on the composition it would draw one run on one engine and " +
    "a run per clip on another. Move it onto the clips it should travel across."

private const val CLIP_ONLY_LOOPING =
  "This effect reads where a frame sits inside the run it is drawn over, and a looping track " +
    "lays its clips down more than once, so there is no single run to measure against. Take " +
    "the loop off the track, or take the effect off the clip."
