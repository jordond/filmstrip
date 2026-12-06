package dev.jordond.filmstrip.media3.internal.transition

import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape

internal val MEDIA3_ONE_VIDEO_INPUT: String =
  "Media3 draws one video input per frame, so it cannot mix two pictures that both come from clips. " +
    "Dissolve into a colour, or export with a backend that mixes two clips."

internal fun media3TransitionLimit(ask: TransitionAsk): String? =
  when {
    !ask.drawsPicture -> null
    ask.shape != TransitionShape.WithColour -> MEDIA3_ONE_VIDEO_INPUT
    else -> null
  }
