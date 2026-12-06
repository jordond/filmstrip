package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.preview.Media3Preview
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.exportRouteOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition

internal fun ResolvedComposition.toMedia3PreviewOnDeviceRoute(bounds: Media3ClipReads): Media3Preview =
  toMedia3Preview(bounds, Media3RoutePicker.Device.exportRouteOf(this))
