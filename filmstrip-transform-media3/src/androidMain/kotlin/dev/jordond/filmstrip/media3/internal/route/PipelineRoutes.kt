package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.VIDEO_PIPELINE
import dev.jordond.filmstrip.VideoPipeline

/**
 * The picker this builder's media3 export, preview and thumbnails all read.
 *
 * It is [Media3RoutePicker.SingleInput] unless the last [FilmstripBuilder.videoPipeline] named
 * [VideoPipeline.MultiInput], which gives [Media3RoutePicker.Device]. The value is read when first asked for, so the
 * call can sit anywhere in the block.
 *
 * @return The picker, built on first use.
 */
@InternalFilmstripApi
@OptIn(ExperimentalFilmstripApi::class)
public fun FilmstripBuilder.media3Routes(): Lazy<Media3RoutePicker> =
  lazy {
    when (optionOrNull(VIDEO_PIPELINE) ?: VideoPipeline.SingleInput) {
      VideoPipeline.SingleInput -> Media3RoutePicker.SingleInput
      VideoPipeline.MultiInput -> Media3RoutePicker.Device
    }
  }
