package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.media.MediaSource

/**
 * Whether [clip] on [track] is a plain solid, which a dissolve beside it folds into a colour.
 *
 * A plain solid is an opaque [MediaSource.Solid] with no effect of its own or of its track, in a composition whose
 * effects all run after the fill is painted. Nothing then touches its colour before the mix, so the plan hands the
 * clip beside it that colour as the other side of the mix and shortens the solid by the window.
 *
 * [edit] is the composition after the inert parts are left out.
 */
internal fun foldsIntoColour(
  clip: Clip,
  track: Track,
  edit: Composition,
): Boolean =
  (clip.source as? MediaSource.Solid)?.color?.alpha == OPAQUE_ALPHA &&
    clip.effects.isEmpty() &&
    track.effects.isEmpty() &&
    edit.effects.all { it.stage == EffectStage.Composite }

private const val OPAQUE_ALPHA = 0xFF
