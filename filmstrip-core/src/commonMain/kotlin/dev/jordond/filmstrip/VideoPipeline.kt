package dev.jordond.filmstrip

/**
 * How a backend that draws one video input per frame by default runs every plan, set with
 * [FilmstripBuilder.videoPipeline].
 *
 * Only the media3 backend reads it. ffmpeg, AVFoundation and WebCodecs draw two pictures at once on their own pipeline
 * and ignore it. The choice applies to export, preview and thumbnails of one [Filmstrip] alike. Naming [MultiInput]
 * needs an opt-in, but `valueOf`, `entries` and a `when` with an `else` branch reach it without one.
 */
public enum class VideoPipeline {
  /**
   * The default pipeline, which draws one video input per frame.
   *
   * A plan that draws two pictures from clips at once, a mix of two clips or a layer over the primary track, is refused
   * with a limit, which names [MultiInput] where opting in would help.
   */
  SingleInput,

  /**
   * The experimental pipeline that draws several video inputs per frame, media3's frame processor on Android.
   *
   * It draws two-clip transitions and video layers. On Android it runs from API 28, with two lanes from API 29, and a
   * plan it cannot run is refused with the reason.
   */
  @ExperimentalFilmstripApi
  MultiInput,
}

/**
 * The option [FilmstripBuilder.videoPipeline] sets, read by a backend's registrar.
 */
@InternalFilmstripApi
public val VIDEO_PIPELINE: OptionKey<VideoPipeline> = OptionKey("videoPipeline")
