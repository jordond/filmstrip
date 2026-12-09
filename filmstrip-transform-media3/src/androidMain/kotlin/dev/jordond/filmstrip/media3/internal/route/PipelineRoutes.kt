package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.OptionKey
import dev.jordond.filmstrip.media3.Media3Config
import dev.jordond.filmstrip.media3.Media3Pipeline

internal val MEDIA3_CONFIG = OptionKey<Media3Config>("media3")

/**
 * The picker this builder's media3 export, preview and thumbnails all read.
 *
 * It is [Media3RoutePicker.SingleInput] unless the last `media3Backend(config)` named
 * [Media3Pipeline.FrameProcessor], which gives [Media3RoutePicker.Device]. The value is read when first asked for, so
 * the call can sit anywhere in the block.
 *
 * @return The picker, built on first use.
 */
@InternalFilmstripApi
@OptIn(ExperimentalFilmstripApi::class)
public fun FilmstripBuilder.media3Routes(): Lazy<Media3RoutePicker> =
  lazy {
    when ((optionOrNull(MEDIA3_CONFIG) ?: Media3Config()).pipeline) {
      Media3Pipeline.SingleInput -> Media3RoutePicker.SingleInput
      Media3Pipeline.FrameProcessor -> Media3RoutePicker.Device
    }
  }
