package dev.jordond.filmstrip.media3.internal

import androidx.media3.transformer.Composition
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.preview.Media3Preview
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.exportRouteOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition

internal fun ResolvedComposition.toMedia3OnDeviceRoute(bounds: Media3ClipReads): Composition =
  toMedia3(bounds, Media3RoutePicker.Device.exportRouteOf(this))

internal fun ResolvedComposition.toMedia3PreviewOnDeviceRoute(bounds: Media3ClipReads): Media3Preview =
  toMedia3Preview(bounds, Media3RoutePicker.Device.exportRouteOf(this))
