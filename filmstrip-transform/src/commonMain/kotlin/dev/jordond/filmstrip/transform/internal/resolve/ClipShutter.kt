package dev.jordond.filmstrip.transform.internal.resolve

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.heldFor
import kotlin.time.Duration

internal fun clipShutterOf(
  clip: Clip,
  info: MediaInfo,
  content: TrackContent,
  effects: List<EffectSpec>,
): Duration? {
  if (content == TrackContent.Audio || info.video == null || clip.source.heldFor != null) return null
  return effects
    .filterNot { it.isInert }
    .mapNotNull { it.motionShutter() }
    .maxOrNull()
    ?.takeIf { it.isPositive() }
}

internal fun shutterAskersOf(effects: List<EffectSpec>): List<EffectId> =
  effects.filterNot { it.isInert }.filter { it.motionShutter()?.isPositive() == true }.map { it.id }

internal const val NO_MOTION_BLUR: String =
  "This backend cannot blur a moving clip, so the footage under this effect stays sharp."
