package dev.jordond.filmstrip.media3.internal.preview

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH

/**
 * How many frames in a row a playing preview keeps off the screen because the frame their motion is measured from was
 * dropped.
 *
 * The next one is drawn sharp.
 */
@InternalFilmstripApi
public val HELD_WITHOUT_REFERENCE: Int = 2

/**
 * The most frames in a row that media3 drops ahead of the effects.
 *
 * A playing preview measures motion from a frame one further back than this at most, or [SHUTTER_REACH] when that is
 * further.
 */
@InternalFilmstripApi
public val MEDIA3_DROPS_IN_A_ROW: Int = 2
