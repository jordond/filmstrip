package dev.jordond.filmstrip.transform.internal.copy

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.audioCodecOf
import dev.jordond.filmstrip.media.clipAudioTrackOf
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.media.videoCodecOf
import dev.jordond.filmstrip.transform.internal.negotiation.ContainerSupport
import dev.jordond.filmstrip.transform.internal.negotiation.copyContainer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import kotlin.time.Duration

internal class CopySupport(
  val supportsCopy: Boolean,
  val containers: ContainerSupport,
  val copyLimit: (MediaInfo) -> CopyBlocker? = { null },
)

internal class CopyVerdict(
  val blockers: List<CopyBlocker>,
  val container: Container?,
)

internal fun copyBlockers(
  support: CopySupport,
  edit: Composition,
  spec: ExportSpec,
  heightPx: Int?,
  sourceSize: Size,
  requestedSize: Size,
  copyOpening: Duration?,
  info: MediaInfo,
  copyPackets: List<CopyPacket>? = null,
): CopyVerdict {
  val copied = copiedInfo(edit, info)
  val container = copyContainer(spec, copied, support.containers, copied.video?.hdrTransfer != null)
  val blockers =
    blockersOf(support, container, edit, spec, heightPx, sourceSize, requestedSize, copyOpening, copied, copyPackets)
  return CopyVerdict(blockers, container)
}

private fun blockersOf(
  support: CopySupport,
  container: Container?,
  edit: Composition,
  spec: ExportSpec,
  heightPx: Int?,
  sourceSize: Size,
  requestedSize: Size,
  copyOpening: Duration?,
  copied: MediaInfo,
  copyPackets: List<CopyPacket>?,
): List<CopyBlocker> =
  buildList {
    if (!support.supportsCopy) add(CopyBlocker.BackendCannotCopy)
    if (container == null) add(CopyBlocker.MuxerRefusesSource)
    if (copied.video?.hasAlpha == true) add(CopyBlocker.SourceHasAlpha)
    support.copyLimit(copied)?.let(::add)
    if (!codecsAreNameable(copied)) add(CopyBlocker.SourceCodecUnnameable)
    if (spec.frameRate != null) add(CopyBlocker.FrameRateSet)
    if (spec.videoCodec != VideoCodec.Auto && spec.videoCodec != VideoCodec.MatchSource) {
      add(CopyBlocker.VideoCodecNamed)
    }
    if (spec.audioCodec != AudioCodec.Auto) add(CopyBlocker.AudioCodecNamed)
    if (heightPx != null) add(CopyBlocker.HeightSet)
    if (spec.videoRate != VideoRate.Auto || spec.audioBitrate != null) add(CopyBlocker.BitrateSet)
    if (sourceSize != requestedSize) add(CopyBlocker.FrameResized)
    if (edit.effects.isNotEmpty()) add(CopyBlocker.CompositionHasEffects)
    if (edit.audioEffects.isNotEmpty()) add(CopyBlocker.CompositionHasAudioEffects)
    if (edit.audio.dropsAStream) add(CopyBlocker.AudioSpecChanged)
    if (edit.audio.scalesSamples) add(CopyBlocker.CompositionGainChanged)

    val track = edit.tracks.singleOrNull()
    if (track == null) {
      add(CopyBlocker.MultipleTracks)
      return@buildList
    }
    if (track.effects.isNotEmpty()) add(CopyBlocker.TrackHasEffects)
    if (track.audioEffects.isNotEmpty()) add(CopyBlocker.TrackHasAudioEffects)
    if (track.start > Duration.ZERO) add(CopyBlocker.TrackStartsLate)
    if (track.content != TrackContent.AudioAndVideo) add(CopyBlocker.TrackDropsAStream)
    if (track.altersGain) add(CopyBlocker.TrackGainChanged)

    val clip = track.clips.singleOrNull()
    if (clip == null) {
      add(CopyBlocker.MultipleClips)
      return@buildList
    }
    if (clip.effects.isNotEmpty()) add(CopyBlocker.ClipHasEffects)
    if (clip.audioEffects.isNotEmpty()) add(CopyBlocker.ClipHasAudioEffects)
    if (clip.altersGain) add(CopyBlocker.ClipGainChanged)
    if (clip.speed != ClipSpeed.Normal && clip.source.heldFor == null) add(CopyBlocker.ClipSpeedChanged)
    if (clip.transitionIn != null || clip.transitionOut != null) add(CopyBlocker.ClipHasTransition)
    if (copyOpening == null) add(CopyBlocker.TrimNotOnSyncSample)
    if (copyPackets?.lacksPresentationTimes() == true) add(CopyBlocker.SourceUntimed)
  }

internal fun exportPath(
  copyKeepsHdr: Boolean,
  hdr: ResolvedHdr,
): ExportPath = if (copyKeepsHdr && hdr == ResolvedHdr.Keep) ExportPath.Copy else ExportPath.Transcode

/**
 * Reads where a stream copy of [composition] could open, keyed the way
 * [dev.jordond.filmstrip.transform.internal.ExportPlanner.negotiate] reads it.
 *
 * Only a single clip on a single track can ever be copied, and only a cut past zero has a sync
 * sample to look for, so at most one [probe] runs. It runs whatever else the spec asks for, because
 * a plan that skipped the probe could not tell a caller whether the trim was the term that cost
 * them the copy.
 */
@InternalFilmstripApi
public suspend fun copyOpenings(
  composition: Composition,
  probe: suspend (MediaSource, Duration) -> Duration?,
): Map<MediaSource, Duration> {
  val clip =
    composition.tracks
      .singleOrNull()
      ?.clips
      ?.singleOrNull() ?: return emptyMap()
  if (clip.source.heldFor != null) return emptyMap()
  val cut = clip.trim?.start?.takeIf { it > Duration.ZERO } ?: return emptyMap()
  return probe(clip.source, cut)?.let { mapOf(clip.source to it) } ?: emptyMap()
}

internal fun copyOpening(
  clip: Clip,
  opening: Duration?,
): Duration? {
  val asked = clip.trim?.start ?: return Duration.ZERO
  if (asked == Duration.ZERO) return Duration.ZERO
  val sync = opening ?: return null
  if (sync > asked) return null
  return sync.takeIf { asked - it <= clip.snapWithin }
}

private fun copiedInfo(
  edit: Composition,
  info: MediaInfo,
): MediaInfo {
  val clip =
    edit.tracks
      .singleOrNull()
      ?.clips
      ?.singleOrNull() ?: return info
  return MediaInfo(info.duration, info.video, listOfNotNull(clipAudioTrackOf(clip, info)), info.isExportable)
}

private fun codecsAreNameable(info: MediaInfo): Boolean {
  val video = info.video
  val audio = info.audio
  return (video == null || videoCodecOf(video.codec.kind) != null) &&
    (audio == null || audioCodecOf(audio.codec.kind) != null)
}

private val AudioSpec.dropsAStream: Boolean
  get() =
    when (this) {
      is AudioSpec.Remove, is AudioSpec.AudioOnly -> true
      is AudioSpec.Keep, is AudioSpec.Mute, is AudioSpec.Volume -> false
    }

private val AudioSpec.scalesSamples: Boolean
  get() =
    when (this) {
      is AudioSpec.Mute -> true
      is AudioSpec.Volume -> gain != 1f
      is AudioSpec.Keep, is AudioSpec.Remove, is AudioSpec.AudioOnly -> false
    }

private val AudioLevel.isUnity: Boolean
  get() =
    when (this) {
      is AudioLevel.Inherit -> true
      is AudioLevel.Volume -> gain == 1f
      is AudioLevel.Mute, is AudioLevel.Envelope -> false
    }

private val Track.altersGain: Boolean
  get() = !audio.isUnity || fadeIn > Duration.ZERO || fadeOut > Duration.ZERO

private val Clip.altersGain: Boolean
  get() = !audio.isUnity || fadeIn > Duration.ZERO || fadeOut > Duration.ZERO
