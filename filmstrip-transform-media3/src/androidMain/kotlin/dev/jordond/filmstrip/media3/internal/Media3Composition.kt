package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.AudioCodecArm
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.codec.VideoCodecArm
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.carriesAudio
import dev.jordond.filmstrip.edit.carriesVideo
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.internal.unlisted
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.fill.FillFlatten
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.effectsOverFill
import dev.jordond.filmstrip.transform.internal.resolve.effectsUnderFill
import dev.jordond.filmstrip.transform.internal.resolve.showsFill
import kotlin.time.Duration

/**
 * Builds the media3 composition this plan runs as.
 *
 * The size stage is pinned on each clip: its own chain, composition-level geometry included, ends on a pass that places
 * it in the output frame at its own placement, which is what lets clips of differing sizes concatenate. A normalized
 * measurement in a composition-level effect is then a fraction of the frame that will really be written.
 *
 * A track's video lands on the output frame grid and its audio lands exactly where the plan put it, so a track carrying
 * both lowers to a video sequence followed by an audio one. A copy lays each of a track's kinds as its own sequence at
 * the exact times the plan resolved, so its video can stop on the plan's grid while its audio runs to the clip's end.
 *
 * A clip's audio effects run on its own item ahead of its level, and the composition's run on the finished mix,
 * which a sequence of silence holds to the length of the timeline.
 *
 * Every clip's chain is lowered before the composition's, in track and clip order, which is the order `wrapper` sees
 * them in. A clip that covers no slot of the grid lays no video, so its chain is never lowered.
 *
 * @param bounds The samples each clip decodes, read off its container by `readClips`.
 * @throws Media3LoweringFailure when a source cannot be lowered.
 */
@InternalFilmstripApi
public fun ResolvedComposition.toMedia3(bounds: Media3ClipReads): Composition =
  toMedia3(UnwrappedEffects, bounds, ownsAudioSpeed = true, exactLengths = true, writesEverySlot = true)

/**
 * Builds the media3 composition this plan runs as, with every clip's chain seen by [wrapper].
 *
 * An export sets [ownsAudioSpeed] so each clip's audio opens on its trim start and runs at its speed through
 * filmstrip's own processors. A player leaves it unset, since it refuses a processor that changes an item's length.
 *
 * An export sets [exactLengths] so a still or a gap is laid by its exact length. A player holds one for whole
 * milliseconds, so it leaves it unset, and so does a frame reader.
 *
 * An export and a player set [writesEverySlot] so each clip's video is drawn on every slot it covers. A frame reader
 * leaves it unset, since it draws the one frame it is asked for.
 *
 * A player gives [slotPin] to the repeats it draws, so a paused one can hold a slot.
 *
 * A player sets [liveGain] so the level of a clip it is already playing can be changed in place.
 *
 * A player and a frame reader set [drawsFrames], since they draw a copy's frames themselves where an export writes the
 * source's samples. A copied SD clip then opens on [SdPrimariesHead].
 */
internal fun ResolvedComposition.toMedia3(
  wrapper: EffectWrapper,
  bounds: Media3ClipReads,
  ownsAudioSpeed: Boolean,
  exactLengths: Boolean,
  liveGain: Boolean = false,
  writesEverySlot: Boolean = false,
  slotPin: SlotPin? = null,
  drawsFrames: Boolean = false,
): Composition {
  val keepAudio = output.audioCodec != AudioCodec.None
  val keepVideo = audio != AudioSpec.AudioOnly
  val lowering =
    Lowering(this, wrapper, bounds, ownsAudioSpeed, exactLengths, liveGain, writesEverySlot, slotPin, drawsFrames)
  val sequences =
    tracks
      .filter { it.clips.isNotEmpty() }
      .flatMap { track ->
        // The plan already holds every pass a looping track lays, so no sequence is ever asked to
        // repeat itself. media3 repeats by item index and a leading gap is one of those items, which
        // would open a pass every start plus length where the other three open one every length.
        if (path == ExportPath.Copy) {
          track.trackTypes(keepAudio, keepVideo).mapNotNull { lowering.exactSequence(track, setOf(it)) }
        } else {
          listOfNotNull(
            if (keepVideo && track.content.carriesVideo) lowering.gridSequence(track) else null,
            if (keepAudio && track.content.carriesAudio) {
              lowering.exactSequence(track, setOf(C.TRACK_TYPE_AUDIO))
            } else {
              null
            },
          )
        }
      }

  if (sequences.isEmpty()) {
    throw Media3LoweringFailure(
      FilmstripError.InvalidComposition(CompositionProblem.NothingToEncode, NOTHING_CONTRIBUTES, null, null),
    )
  }
  // media3's mix ends with its last audio sequence and a composition with none has no mix, so the composition's
  // audio effects get a sequence of silence as long as the timeline to run over.
  val silence =
    if (keepAudio && mixAudioEffects.isNotEmpty() && path != ExportPath.Copy) {
      EditedMediaItemSequence
        .Builder(setOf(C.TRACK_TYPE_AUDIO))
        .addGap(duration.inWholeMicroseconds)
        .build()
    } else {
      null
    }
  // media3 only transmuxes more than one sequence when told to, and a copy split across two is still a copy.
  val transmuxes = path == ExportPath.Copy && sequences.size > 1

  return Composition
    .Builder(sequences + listOfNotNull(silence))
    .setTransmuxVideo(transmuxes)
    .setTransmuxAudio(transmuxes)
    .setEffects(
      Effects(
        if (keepAudio) kernelProcessors(mixAudioEffects, Duration.ZERO) else emptyList(),
        if (keepVideo) compositionVideoEffects(wrapper) else emptyList(),
      ),
    ).setHdrMode(
      when (hdr) {
        ResolvedHdr.Keep -> Composition.HDR_MODE_KEEP_HDR
        // Google's own recommendation over the MediaCodec path.
        ResolvedHdr.ToneMap -> Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
      },
    ).build()
}

/**
 * The output video MIME type, which is always one media3 will encode.
 */
internal fun VideoCodec.toMimeType(): String =
  when (arm()) {
    VideoCodecArm.H264 -> {
      MimeTypes.VIDEO_H264
    }
    VideoCodecArm.Hevc -> {
      MimeTypes.VIDEO_H265
    }
    // The planner resolves Auto and MatchSource against the device's real encoder list before a plan exists, and
    // media3's ladder never offers Vp9, Vp8 or Av1, so none of them should reach here. They error,
    // so a ladder change that forgets this function fails loudly.
    VideoCodecArm.Auto, VideoCodecArm.MatchSource, VideoCodecArm.Vp9, VideoCodecArm.Vp8, VideoCodecArm.Av1 -> {
      error(
        "media3 has no encoder for $this.",
      )
    }
  }

/**
 * The output audio MIME type, or null when the output carries no audio track.
 */
internal fun AudioCodec.toMimeType(): String? =
  when (arm()) {
    AudioCodecArm.None -> null
    // Android's only muxer-supported audio encoder in the AAC family, and the only one an export
    // resolves to on this platform.
    AudioCodecArm.Aac -> MimeTypes.AUDIO_AAC
    // These error, so a resolver change that starts picking one for an export fails loudly. A graded
    // plan can carry any of them, but it writes no file and never asks for a MIME type.
    AudioCodecArm.Auto, AudioCodecArm.Alac, AudioCodecArm.Opus -> error("media3 has no encoder for $this.")
    AudioCodecArm.Mp3, AudioCodecArm.Flac, AudioCodecArm.Vorbis -> error("media3 has no encoder for $this.")
  }

/**
 * Names a MIME type media3 reported back, for an adjustment a caller reads.
 *
 * Falls through to the MIME type itself rather than guessing, because media3 negotiates against the
 * muxer's whole list and can land on a codec filmstrip has no name for.
 */
internal fun videoCodecName(mimeType: String): String =
  when (mimeType) {
    MimeTypes.VIDEO_H265 -> VideoCodec.Hevc.toString()
    MimeTypes.VIDEO_H264 -> VideoCodec.H264.toString()
    else -> mimeType
  }

/**
 * Names an audio MIME type media3 reported back. See [videoCodecName].
 */
internal fun audioCodecName(mimeType: String): String =
  when (mimeType) {
    MimeTypes.AUDIO_AAC -> AudioCodec.Aac.toString()
    else -> mimeType
  }

/**
 * The composition-level video effect chain, with a flatten pass between the effects under the fill
 * and the ones over it when a letterbox bar or a timeline gap can reach the output frame.
 *
 * [FillFlatten] runs after [effectsUnderFill] and before [effectsOverFill], so a grade never reaches
 * a bar or a gap it was not given a color for, and an overlay draws over the fill wherever it was
 * placed. That ordering is a rule every backend honours, not a media3 detail.
 */
internal fun ResolvedComposition.compositionVideoEffects(wrapper: EffectWrapper = UnwrappedEffects): List<Effect> {
  val flatten = if (showsFill) listOf(FillFlatten(fill.flattenColor(), hdrTransfer)) else emptyList()

  return (effectsUnderFill.toMedia3Effects() + flatten + effectsOverFill.toMedia3Effects()).map(wrapper::wrap)
}

// Only Fill.Solid names a color of its own. A gap has no frame to blur, so Fill.Blurred flattens to black.
private fun Fill.flattenColor(): Int =
  when (this) {
    is Fill.Solid -> color
    is Fill.Blurred -> BLACK
    is Fill.Unlisted -> unlisted()
  }

private fun ResolvedTrack.trackTypes(
  keepAudio: Boolean,
  keepVideo: Boolean,
): Set<Int> =
  buildSet {
    if (keepVideo && content.carriesVideo) add(C.TRACK_TYPE_VIDEO)
    if (keepAudio && content.carriesAudio) add(C.TRACK_TYPE_AUDIO)
  }

private const val BLACK = 0xFF000000.toInt()

private const val NOTHING_CONTRIBUTES = "Nothing in this composition contributes a track to encode."
