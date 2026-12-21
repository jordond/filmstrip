package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.time.timeRangeOf
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.clipOf
import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVMutableAudioMix
import platform.AVFoundation.AVMutableAudioMixInputParameters
import platform.AVFoundation.AVMutableCompositionTrack
import platform.CoreFoundation.CFRelease
import kotlin.time.Duration

@OptIn(ExperimentalForeignApi::class)
internal fun List<Pair<AVMutableCompositionTrack, List<Placement>>>.toAudioMix(
  taps: List<AvKernelTap?> = map { null },
  writesGain: Boolean = true,
): AVMutableAudioMix? {
  if (taps.all { it == null } && all { (_, placements) -> placements.all { it.clip.gain.constant == 1f } }) return null

  val parameters =
    mapIndexed { index, (media, placements) ->
      AVMutableAudioMixInputParameters().apply {
        setTrackID(media.trackID)
        if (writesGain) placements.forEach { it.writeGain(this) }
        taps[index]?.let { tap ->
          val reference = kernelTapOf(tap) ?: throw AvLoweringFailure(FilmstripError.Underlying(null, NO_TAP))
          setAudioTapProcessor(reference)
          CFRelease(reference)
        }
      }
    }

  return AVMutableAudioMix().apply { setInputParameters(parameters) }
}

internal class LaidAudio(
  val media: AVMutableCompositionTrack,
  val placements: List<Placement>,
  val track: Int?,
)

@OptIn(ExperimentalForeignApi::class)
internal class AvAudioGraph(
  private val laid: List<LaidAudio>,
  resolved: ResolvedComposition,
  private val plays: Boolean,
) {
  private val hosted = plays && resolved.hasAudioEffects

  private val bedded = laid.any { it.track == null }

  private val clipOf: List<List<Int>> =
    laid.map { each ->
      val clips = each.track?.let { resolved.tracks[it].clips }.orEmpty()
      each.placements.map { placed -> clips.indexOfFirst { it === placed.clip } }
    }

  private val trackTaps: List<AvKernelTap?> =
    if (hosted) {
      laid.mapIndexed { index, each ->
        AvKernelTap(each.placements.hostedSpans(), resolved.tapMix(index))
      }
    } else {
      laid.map { null }
    }

  val taps: List<AvKernelTap> = trackTaps.filterNotNull()

  var mix: AVMutableAudioMix? = laid.map { it.media to it.placements }.toAudioMix(trackTaps, writesGain = !hosted)
    private set

  val failure: FilmstripError? get() = taps.firstNotNullOfOrNull { it.failure }

  fun takes(resolved: ResolvedComposition): Boolean {
    val reachable = if (hosted) resolved.hasAudioEffects else !resolved.hasAudioEffects
    return reachable && clipOf.all { clips -> clips.all { it >= 0 } }
  }

  fun update(resolved: ResolvedComposition) {
    require(takes(resolved)) { "This composition's audio was laid for a plan a swap cannot reach from here." }
    val placed =
      laid.mapIndexed { index, each ->
        val clips = each.track?.let { resolved.tracks[it].clips }.orEmpty()
        each.placements.mapIndexed { at, placement -> placement.laying(clips[clipOf[index][at]]) }
      }
    if (hosted) {
      trackTaps.forEachIndexed { index, tap -> tap?.swap(placed[index].hostedSpans(), resolved.tapMix(index)) }
    } else {
      mix = laid.mapIndexed { index, each -> each.media to placed[index] }.toAudioMix(trackTaps)
    }
  }

  private fun List<Placement>.hostedSpans(): List<TapSpan> =
    map { TapSpan(TimeRange.of(it.start, it.end), it.clip.audioEffects, it.clip.gain) }

  private fun ResolvedComposition.tapMix(track: Int): TapMix =
    TapMix(mixAudioEffects, carriesAdditive = if (bedded) laid[track].track == null else track == 0)
}

internal val ResolvedComposition.hasAudioEffects: Boolean
  get() = mixAudioEffects.isNotEmpty() || tracks.any { track -> track.clips.any { it.audioEffects.isNotEmpty() } }

@OptIn(ExperimentalForeignApi::class)
private fun Placement.writeGain(parameters: AVMutableAudioMixInputParameters) {
  val constant = clip.gain.constant
  if (constant != null) {
    parameters.setVolumeRampFromStartVolume(
      constant,
      toEndVolume = constant,
      timeRange = timeRangeOf(start, end - start),
    )
    return
  }

  clip.gain.segments.forEach { segment ->
    val segmentStart = start + segment.start
    val length = segment.end - segment.start
    if (length <= Duration.ZERO) {
      parameters.setVolume(segment.endGain, atTime = segmentStart.toCMTime())
    } else {
      parameters.setVolumeRampFromStartVolume(
        segment.startGain,
        toEndVolume = segment.endGain,
        timeRange = timeRangeOf(segmentStart, length),
      )
    }
  }
}

private const val NO_TAP =
  "MediaToolbox refused an audio processing tap, so a clip's audio effects have nothing to run in."
