package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource

/**
 * Whether this track of [edit] is a layer drawn over the tracks before it.
 *
 * A layer is any track after the primary whose content is not [TrackContent.Audio] and that holds at least one clip
 * whose source has a picture: a video stream, a still or a solid. A track of audio-only sources is a bed and changes
 * no picture, whatever its content says. [infos] holds what each source was probed as.
 */
@InternalFilmstripApi
public fun Track.isLayerIn(
  edit: Composition,
  infos: Map<MediaSource, MediaInfo>,
): Boolean =
  this !== edit.tracks.firstOrNull() &&
    content != TrackContent.Audio &&
    clips.any { it.source.hasPicture(infos[it.source]) }

/**
 * Whether this source draws a picture: a solid, a still, or media whose probed [info] holds a video stream.
 *
 * A clip on a layer whose source has none leaves the layer absent over its span.
 */
@InternalFilmstripApi
public fun MediaSource.hasPicture(info: MediaInfo?): Boolean =
  this is MediaSource.Solid || this is MediaSource.Image || info?.video != null
