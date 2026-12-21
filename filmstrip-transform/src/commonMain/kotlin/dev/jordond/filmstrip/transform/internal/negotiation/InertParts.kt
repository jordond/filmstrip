package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.audio.AudioEffectSpec
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.overlapsOf
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.canonicalOrder
import dev.jordond.filmstrip.effects.color.fusedColorMatrices
import dev.jordond.filmstrip.effects.color.identityColorRuns
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.CropRect
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.keepsWholeFrame
import dev.jordond.filmstrip.effects.overlay.OverlayEffect
import dev.jordond.filmstrip.effects.overlay.drawsNothingWithin
import dev.jordond.filmstrip.export.InertNotice
import dev.jordond.filmstrip.export.InertReason
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.geometry.ClipPlacement
import dev.jordond.filmstrip.transform.internal.geometry.frameAfter
import dev.jordond.filmstrip.transform.internal.geometry.frameThrough
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.runLengthOf
import kotlin.time.Duration

internal class InertElision(
  val edit: Composition,
  val notices: List<InertNotice>,
)

internal fun withoutInert(
  edit: Composition,
  ask: Ask,
  framing: Framing,
  streams: Streams,
): InertElision {
  val windows = laidWindows(edit, ask) { _, _, _ -> return InertElision(edit, emptyList()) }
  val duration = windows.duration
  val laid =
    edit.tracks.mapIndexed { index, track ->
      val lengths = windows.tracks[index].map { it.length }
      val overlaps = overlapsOf(track.clips.map { it.transitionIn }, track.looping)
      val runLength = runLengthOf(track.looping, track.start, lengths, overlaps, duration)
      if (trackRefusal(index, track, lengths, runLength) != null) return InertElision(edit, emptyList())
      LaidSpans(track, passesCovering(lengths, overlaps, runLength).groupBy({ it.index }, { it.spanFrom(track.start) }))
    }

  val notices = mutableListOf<InertNotice>()
  val primary = edit.tracks.first()
  val primaryFrames = primary.clips.map { clip -> clipOutFrame(clip, primary, ask) }
  val tracks =
    laid.mapIndexed { trackIndex, (track, spans) ->
      val reaches =
        track.clips.mapIndexed { clipIndex, clip ->
          Reach(clip.effects + track.effects, clipEntryFrame(clip, ask), spans[clipIndex].orEmpty())
        }
      val identity = identityAcross(reaches, track.effects)
      val transitions =
        TransitionRender(track, streams, track.clips.map { clipIsSilent(edit, streams, track, it, ask) })
      val clips =
        track.clips.mapIndexed { clipIndex, clip ->
          val where = "clip $clipIndex of track $trackIndex"
          val effects =
            clip.effects.withoutInert(listOf(reaches[clipIndex]), identity.clips[clipIndex], where, notices)
          val silent = clipIsSilent(edit, streams, track, clip, ask)
          val (fadeIn, fadeOut) = fadesWithout(clip.fadeIn, clip.fadeOut, silent, where, notices)
          clip
            .withEffects(effects)
            .withTransitionIn(transitions.inWithout(clipIndex, where, notices))
            .withTransitionOut(transitions.outWithout(clipIndex, where, notices))
            .withAudioEffects(clip.audioEffects.withoutInert(silent, where, notices))
            .withFadeIn(fadeIn)
            .withFadeOut(fadeOut)
            .withSpeed(speedWithout(clip, where, notices))
        }
      val where = "track $trackIndex"
      if (trackIndex > 0 && track.placement?.opacity == 0f && track.isLayerIn(edit, ask.infos)) {
        notices +=
          InertNotice(PLACEMENT, InertReason.NeverVisible, "The layer on $where has an opacity of zero, $NOT_DRAWN")
      }
      val silent = track.clips.all { clipIsSilent(edit, streams, track, it, ask) }
      val (fadeIn, fadeOut) = fadesWithout(track.fadeIn, track.fadeOut, silent, where, notices)
      track
        .withClips(clips)
        .withEffects(track.effects.withoutInert(reaches, identity.track, where, notices))
        .withAudioEffects(track.audioEffects.withoutInert(silent, where, notices))
        .withFadeIn(fadeIn)
        .withFadeOut(fadeOut)
    }

  val whole = TimeRange.of(Duration.ZERO, duration)
  val compositionReaches =
    listOf(Reach(edit.effects, framing.compositionInputSize, listOf(whole))) +
      primaryFrames.map { Reach(edit.effects, it, listOf(whole)) }
  val effects =
    edit.effects.withoutInert(compositionReaches, edit.effects.identityColorRuns(), "the composition", notices)

  val mixIsSilent = !streams.keepAudio || edit.audio == AudioSpec.Mute
  val audioEffects = edit.audioEffects.withoutInert(mixIsSilent, "the composition", notices)

  val gapIsShown =
    streams.keepVideo &&
      tracks.first().let { track ->
        track.content != TrackContent.Audio &&
          (
            track.clips
              .first()
              .transitionIn
              .drawsFromGap() ||
              (
                !track.looping &&
                  track.clips
                    .last()
                    .transitionOut
                    .drawsFromGap()
              )
          )
      }
  val fillIsInert =
    edit.fill != Fill.Black &&
      !gapIsShown &&
      primary.start <= Duration.ZERO &&
      primary.clips.all { clip -> clipPlacement(clip, primary, framing, ask)?.leavesBars == false } &&
      primary.clips.none {
        ask.infos
          .getValue(it.source)
          .video
          ?.hasAlpha == true
      }
  val fill =
    if (fillIsInert) {
      notices += InertNotice(FILL, InertReason.NoChangeToFrame, FILL_COVERED)
      Fill.Black
    } else {
      edit.fill
    }

  if (notices.isEmpty()) return InertElision(edit, emptyList())
  val elided =
    edit
      .withTracks(tracks)
      .withEffects(effects)
      .withFill(fill)
      .withAudioEffects(audioEffects)
  return InertElision(elided, notices)
}

private class TransitionRender(
  private val track: Track,
  private val streams: Streams,
  private val silent: List<Boolean>,
) {
  private val overlaps = overlapsOf(track.clips.map { it.transitionIn }, track.looping)
  private val draws = streams.keepVideo && track.content != TrackContent.Audio

  fun inWithout(
    index: Int,
    where: String,
    notices: MutableList<InertNotice>,
  ): Transition? {
    val transition = track.clips[index].transitionIn ?: return null
    val faded = transition.kind is TransitionKind.FadeThrough
    val neighbour =
      when {
        !faded -> null
        index > 0 -> index - 1
        track.looping -> track.clips.lastIndex
        else -> null
      }
    val ramps = !(faded && transition.audio == AudioCrossfade.Cut)
    val sounds = ramps && (!silent[index] || neighbour?.let { !silent[it] } == true)
    if (overlaps[index] != Duration.ZERO || draws || sounds) return transition
    notices += transitionNotice(TRANSITION_IN, where)
    return null
  }

  fun outWithout(
    index: Int,
    where: String,
    notices: MutableList<InertNotice>,
  ): Transition? {
    val transition = track.clips[index].transitionOut ?: return null
    val ramps = !(transition.kind is TransitionKind.FadeThrough && transition.audio == AudioCrossfade.Cut)
    if (draws || (ramps && !silent[index])) return transition
    notices += transitionNotice(TRANSITION_OUT, where)
    return null
  }
}

private fun transitionNotice(
  subject: String,
  where: String,
): InertNotice =
  InertNotice(
    subject,
    InertReason.NoStreamToApplyTo,
    "The $subject on $where has no picture or audio to apply to, so it was left out.",
  )

private fun Transition?.drawsFromGap(): Boolean = this != null && kind !is TransitionKind.FadeThrough

private class Reach(
  val chain: List<EffectSpec>,
  val entry: Size?,
  val spans: List<TimeRange>,
)

private data class LaidSpans(
  val track: Track,
  val spans: Map<Int, List<TimeRange>>,
)

private class IdentityColor(
  val clips: List<List<EffectSpec>>,
  val track: List<EffectSpec>,
)

private fun identityAcross(
  reaches: List<Reach>,
  trackEffects: List<EffectSpec>,
): IdentityColor {
  val runs =
    reaches.map { reach ->
      val identity = reach.chain.identityColorRuns()
      canonicalOrder(reach.chain)
        .fusedColorMatrices()
        .map { it.sources }
        .filter { run -> run.all { spec -> identity.any { it === spec } } }
    }
  var track = trackEffects.filter { spec -> runs.all { clipRuns -> clipRuns.any { run -> run.any { it === spec } } } }

  fun List<EffectSpec>.goes() = all { member -> trackEffects.none { it === member } || track.any { it === member } }

  while (true) {
    val kept =
      track.filter { spec ->
        runs.all { clipRuns -> clipRuns.filter { run -> run.any { it === spec } }.all { it.goes() } }
      }
    if (kept.size == track.size) break
    track = kept
  }
  return IdentityColor(runs.map { clipRuns -> clipRuns.filter { it.goes() }.flatten() }, track)
}

private fun List<EffectSpec>.withoutInert(
  reaches: List<Reach>,
  identityColor: List<EffectSpec>,
  where: String,
  notices: MutableList<InertNotice>,
): List<EffectSpec> {
  if (isEmpty()) return this
  return filterNot { spec ->
    val reason =
      when {
        identityColor.any { it === spec } -> InertReason.NoChangeToFrame
        spec.isInert -> InertReason.NoChangeToFrame
        spec.changesNoGeometry(reaches) -> InertReason.NoChangeToFrame
        spec is OverlayEffect && reaches.isNotEmpty() &&
          reaches.all { reach -> reach.spans.all { spec.drawsNothingWithin(it) } } -> InertReason.NeverVisible
        else -> null
      }
    reason?.also { notices += InertNotice(spec.id.value, it, inertMessage(spec.id, where, it)) } != null
  }
}

private fun List<AudioEffectSpec>.withoutInert(
  silent: Boolean,
  where: String,
  notices: MutableList<InertNotice>,
): List<AudioEffectSpec> {
  if (isEmpty()) return this
  return filterNot { spec ->
    val reason =
      when {
        silent -> InertReason.NoStreamToApplyTo
        spec.isInert -> InertReason.NoChangeToAudio
        else -> null
      }
    reason?.also { notices += InertNotice(spec.id.value, it, inertMessage(spec.id, where, it)) } != null
  }
}

private fun EffectSpec.changesNoGeometry(reaches: List<Reach>): Boolean =
  when (this) {
    is Rotate -> {
      degrees % FULL_TURN_DEGREES == 0
    }
    is CropRect -> {
      rect == NormalizedRect.Full
    }
    is KenBurns -> {
      from == NormalizedRect.Full && to == NormalizedRect.Full
    }
    is Crop -> {
      reaches.isNotEmpty() &&
        reaches.all { reach -> reach.frameEntering(this)?.let(::keepsWholeFrame) == true }
    }
    else -> {
      false
    }
  }

private fun Reach.frameEntering(spec: EffectSpec): Size? {
  var size = entry ?: return null
  for (step in canonicalOrder(chain)) {
    if (step === spec) return size
    size = frameAfter(step, size)
  }
  return null
}

private fun clipEntryFrame(
  clip: Clip,
  ask: Ask,
): Size? =
  ask.infos
    .getValue(clip.source)
    .video
    ?.displaySize

private fun clipPlacement(
  clip: Clip,
  track: Track,
  framing: Framing,
  ask: Ask,
): ClipPlacement? =
  clipEntryFrame(clip, ask)?.let { entry ->
    placementOf(entry, listOf(clip.effects + track.effects, framing.compositionGeometry), framing.naturalSize)
  }

private fun clipOutFrame(
  clip: Clip,
  track: Track,
  ask: Ask,
): Size? = clipEntryFrame(clip, ask)?.let { frameThrough(it, listOf(clip.effects + track.effects)) }

internal fun hasAudibleAudio(
  edit: Composition,
  streams: Streams,
  ask: Ask,
): Boolean = edit.tracks.any { track -> track.clips.any { !clipIsSilent(edit, streams, track, it, ask) } }

internal fun clipIsSilent(
  edit: Composition,
  streams: Streams,
  track: Track,
  clip: Clip,
  ask: Ask,
): Boolean =
  !streams.keepAudio ||
    edit.audio == AudioSpec.Mute ||
    track.content == TrackContent.Video ||
    track.audio == AudioLevel.Mute ||
    clip.audio == AudioLevel.Mute ||
    ask.infos.getValue(clip.source).audio == null

private fun fadesWithout(
  fadeIn: Duration,
  fadeOut: Duration,
  silent: Boolean,
  where: String,
  notices: MutableList<InertNotice>,
): Pair<Duration, Duration> {
  if (!silent) return fadeIn to fadeOut
  if (fadeIn >
    Duration.ZERO
  ) {
    notices += InertNotice(FADE_IN, InertReason.NoStreamToApplyTo, fadeMessage(FADE_IN, where))
  }
  if (fadeOut > Duration.ZERO) {
    notices += InertNotice(FADE_OUT, InertReason.NoStreamToApplyTo, fadeMessage(FADE_OUT, where))
  }
  return Duration.ZERO to Duration.ZERO
}

private fun speedWithout(
  clip: Clip,
  where: String,
  notices: MutableList<InertNotice>,
): ClipSpeed {
  if (clip.source.heldFor == null || clip.speed == ClipSpeed.Normal) return clip.speed
  notices +=
    InertNotice(
      SPEED,
      InertReason.NoChangeToFrame,
      "The speed on $where changes nothing on a still or a solid, so it was left out.",
    )
  return ClipSpeed.Normal
}

private fun inertMessage(
  id: EffectId,
  where: String,
  reason: InertReason,
): String =
  when (reason) {
    InertReason.NeverVisible -> "The $id on $where is never drawn, so it was left out."
    InertReason.NoStreamToApplyTo -> fadeMessage(id.value, where)
    InertReason.NoChangeToAudio -> "The $id on $where leaves every sample as it was, so it was left out."
    else -> "The $id on $where leaves every pixel as it was, so it was left out."
  }

private fun fadeMessage(
  subject: String,
  where: String,
): String = "The $subject on $where has no audio to apply to, so it was left out."

private const val FULL_TURN_DEGREES = 360
private const val FILL = "fill"
private const val FADE_IN = "fadeIn"
private const val TRANSITION_IN = "transitionIn"
private const val TRANSITION_OUT = "transitionOut"
private const val FADE_OUT = "fadeOut"
private const val SPEED = "speed"
private const val PLACEMENT = "placement"
private const val NOT_DRAWN = "so it is never drawn. It stays laid, and any sound it has still plays."
private const val FILL_COVERED = "The first track starts at zero and its clips cover the frame, so no fill is seen."
