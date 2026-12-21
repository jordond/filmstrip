package dev.jordond.filmstrip.media3.internal

import android.os.Build
import android.util.Rational
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.VideoFrameAggregationParameters
import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.fill.FillFlatten
import dev.jordond.filmstrip.media3.internal.route.LaneCompositorSettings
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.laneCompositorSettings
import dev.jordond.filmstrip.media3.internal.route.layerIndices
import dev.jordond.filmstrip.media3.internal.route.routeGrade
import dev.jordond.filmstrip.media3.internal.route.signalPassesOf
import dev.jordond.filmstrip.media3.internal.transition.throughFillPass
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
 * On the frame processor route every item chain ends on the composition effects under the fill and the fill itself, so
 * each picture is finished and opaque before two of them share a frame. The composition chain then holds only the
 * colour edge pass and the effects over the fill.
 *
 * On that route a track whose clips overlap lays one video sequence per lane, each covering the whole track with gaps
 * where the other lane's clips sit. The compositor reads the lanes per frame, showing the one a clip covers and mixing
 * both inside a transition, so two pictures mix over each one's fill and under the colour edge pass.
 *
 * @param bounds The samples each clip decodes, read off its container by `readClips`.
 * @param route The route the export draws through, as its `Media3RoutePicker` picked it.
 * @throws Media3LoweringFailure when a source cannot be lowered.
 */
@InternalFilmstripApi
public fun ResolvedComposition.toMedia3(
  bounds: Media3ClipReads,
  route: Media3Route,
  sdkInt: Int = Build.VERSION.SDK_INT,
): Composition =
  toMedia3(
    UnwrappedEffects,
    bounds,
    ownsAudioSpeed = true,
    exactLengths = true,
    writesEverySlot = true,
    route = route,
    sdkInt = sdkInt,
  )

internal fun ResolvedComposition.toMedia3(
  wrapper: EffectWrapper,
  bounds: Media3ClipReads,
  ownsAudioSpeed: Boolean,
  exactLengths: Boolean,
  liveGain: Boolean = false,
  writesEverySlot: Boolean = false,
  slotPin: SlotPin? = null,
  hidden: HiddenFrames? = null,
  drawsFrames: Boolean = false,
  route: Media3Route,
  sdkInt: Int = Build.VERSION.SDK_INT,
): Composition {
  val keepAudio = output.audioCodec != AudioCodec.None
  val keepVideo = audio != AudioSpec.AudioOnly
  val lanes = laneSettingsOn(route, keepVideo)
  val lowering =
    Lowering(
      this,
      wrapper,
      bounds,
      ownsAudioSpeed,
      exactLengths,
      liveGain,
      writesEverySlot,
      slotPin,
      hidden,
      drawsFrames,
      route,
      lanes,
      sdkInt,
    )
  val laid = tracks.filter { it.clips.isNotEmpty() }
  val sequences =
    if (path == ExportPath.Copy) {
      laid.flatMap { track ->
        track.trackTypes(keepAudio, keepVideo).flatMap { lowering.exactSequences(track, setOf(it)) }
      }
    } else {
      (if (keepVideo) lowering.videoSequences() else emptyList()) +
        if (keepAudio) {
          laid
            .filter { it.content != TrackContent.Video }
            .flatMap { lowering.exactSequences(it, setOf(C.TRACK_TYPE_AUDIO)) }
        } else {
          emptyList()
        }
    }

  if (sequences.isEmpty()) {
    throw Media3LoweringFailure(
      FilmstripError.InvalidComposition(CompositionProblem.NothingToEncode, NOTHING_CONTRIBUTES, null, null),
    )
  }
  val silence =
    if (keepAudio && mixAudioEffects.isNotEmpty() && path != ExportPath.Copy) {
      EditedMediaItemSequence
        .Builder(setOf(C.TRACK_TYPE_AUDIO))
        .addGap(duration.inWholeMicroseconds)
        .build()
    } else {
      null
    }
  val transmuxes = path == ExportPath.Copy && sequences.size > 1

  return Composition
    .Builder(sequences + listOfNotNull(silence))
    .apply { lanes?.let { setVideoCompositorSettings(it) } }
    .apply { if (lowering.holdsSlots) setVideoFrameAggregationParameters(output.frameRate.aggregationParameters()) }
    .setTransmuxVideo(transmuxes)
    .setTransmuxAudio(transmuxes)
    .setEffects(
      Effects(
        if (keepAudio) {
          kernelProcessors(mixAudioEffects, Duration.ZERO) + if (exactLengths) outputRateProcessors() else emptyList()
        } else {
          emptyList()
        },
        if (keepVideo) {
          listOfNotNull(SlotTimes(output.frameRate).takeIf { lowering.holdsSlots }) +
            compositionVideoEffects(wrapper, route)
        } else {
          emptyList()
        },
      ),
    ).setHdrMode(
      when (hdr) {
        ResolvedHdr.Keep -> Composition.HDR_MODE_KEEP_HDR
        ResolvedHdr.ToneMap -> Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
      },
    ).build()
}

internal fun VideoCodec.toMimeType(): String =
  when (this) {
    VideoCodec.H264 -> {
      MimeTypes.VIDEO_H264
    }
    VideoCodec.Hevc -> {
      MimeTypes.VIDEO_H265
    }
    VideoCodec.Vp9 -> {
      MimeTypes.VIDEO_VP9
    }
    VideoCodec.Vp8 -> {
      MimeTypes.VIDEO_VP8
    }
    VideoCodec.Auto, VideoCodec.MatchSource, VideoCodec.Av1 -> {
      error(
        "media3 has no encoder for $this.",
      )
    }
  }

internal fun AudioCodec.toMimeType(): String? =
  when (this) {
    AudioCodec.None -> null
    AudioCodec.Aac -> MimeTypes.AUDIO_AAC
    AudioCodec.Opus -> MimeTypes.AUDIO_OPUS
    AudioCodec.Auto, AudioCodec.Alac -> error("media3 has no encoder for $this.")
    AudioCodec.Mp3, AudioCodec.Flac, AudioCodec.Vorbis -> error("media3 has no encoder for $this.")
  }

internal fun videoCodecName(mimeType: String): String =
  when (mimeType) {
    MimeTypes.VIDEO_H265 -> VideoCodec.Hevc.toString()
    MimeTypes.VIDEO_H264 -> VideoCodec.H264.toString()
    MimeTypes.VIDEO_VP9 -> VideoCodec.Vp9.toString()
    MimeTypes.VIDEO_VP8 -> VideoCodec.Vp8.toString()
    else -> mimeType
  }

internal fun audioCodecName(mimeType: String): String =
  when (mimeType) {
    MimeTypes.AUDIO_AAC -> AudioCodec.Aac.toString()
    MimeTypes.AUDIO_OPUS -> AudioCodec.Opus.toString()
    else -> mimeType
  }

internal fun ResolvedComposition.compositionVideoEffects(
  wrapper: EffectWrapper = UnwrappedEffects,
  route: Media3Route = Media3Route.Single,
): List<Effect> {
  val through = if (layerIndices.isEmpty()) listOfNotNull(throughFillPass(route)) else emptyList()
  val underAndFill =
    when (route) {
      Media3Route.Single -> underFillAndFill()
      Media3Route.TwoInput -> emptyList()
    }
  val signal =
    when (route) {
      Media3Route.Single -> emptyList()
      Media3Route.TwoInput -> signalPassesOf(routeGrade)
    }

  return (underAndFill + through + effectsOverFill.toMedia3Effects()).map(wrapper::wrap) + signal
}

private fun ResolvedComposition.laneSettingsOn(
  route: Media3Route,
  keepVideo: Boolean,
): LaneCompositorSettings? =
  if (route == Media3Route.TwoInput && keepVideo && path != ExportPath.Copy) laneCompositorSettings() else null

internal fun ResolvedComposition.itemVideoTail(
  route: Media3Route,
  layer: Int?,
): List<Effect> =
  when {
    route == Media3Route.Single -> emptyList()
    layer != null -> effectsUnderFill.toMedia3Effects() + listOfNotNull(throughFillPass(route, layer))
    layerIndices.isEmpty() -> underFillAndFill()
    else -> underFillAndFill() + listOfNotNull(throughFillPass(route))
  }

private fun ResolvedComposition.underFillAndFill(): List<Effect> =
  effectsUnderFill.toMedia3Effects() +
    if (showsFill) listOf(FillFlatten(fill.flattenColor(), hdrTransfer)) else emptyList()

private fun Fill.flattenColor(): ArgbColor =
  when (val arm = this) {
    is Fill.Solid -> arm.color
    is Fill.Blurred -> ArgbColor.Black
  }

private fun ResolvedTrack.trackTypes(
  keepAudio: Boolean,
  keepVideo: Boolean,
): Set<Int> =
  buildSet {
    if (keepVideo && content != TrackContent.Audio) add(C.TRACK_TYPE_VIDEO)
    if (keepAudio && content != TrackContent.Video) add(C.TRACK_TYPE_AUDIO)
  }

private const val NOTHING_CONTRIBUTES = "Nothing in this composition contributes a track to encode."

private fun FrameRate.aggregationParameters(): VideoFrameAggregationParameters =
  VideoFrameAggregationParameters
    .Builder()
    .setFrameRate(Rational(numerator.toInt(), denominator.toInt()))
    .build()
