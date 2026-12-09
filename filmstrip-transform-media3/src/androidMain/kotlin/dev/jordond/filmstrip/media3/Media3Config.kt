package dev.jordond.filmstrip.media3

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.ExperimentalFilmstripApi

/**
 * Which pipeline the media3 backend draws every plan through.
 *
 * The choice applies to export, preview and thumbnails of one `Filmstrip` alike. Naming [FrameProcessor] needs an
 * opt-in, but `valueOf`, `entries` and a `when` with an `else` branch reach it without one.
 */
public enum class Media3Pipeline {
  /**
   * Media3's default pipeline, which draws one video input per frame.
   *
   * A plan that draws two pictures from clips at once, a mix of two clips or a layer over the primary track, is refused
   * with a limit, which names [FrameProcessor] where opting in would help.
   */
  SingleInput,

  /**
   * Media3's experimental frame processor, which draws every plan the device can run on it.
   *
   * It draws two-clip transitions and video layers. It runs from API 28, with two lanes from API 29, and a plan it
   * cannot run is refused with the reason.
   */
  @ExperimentalFilmstripApi
  FrameProcessor,
}

/**
 * How the media3 backend draws.
 *
 * @property pipeline The pipeline every plan draws through, [Media3Pipeline.SingleInput] by default.
 */
@Poko
public class Media3Config(
  public val pipeline: Media3Pipeline = Media3Pipeline.SingleInput,
) {
  /**
   * Copies this config with another pipeline.
   *
   * @param pipeline The pipeline every plan draws through.
   * @return The copy.
   */
  public fun withPipeline(pipeline: Media3Pipeline): Media3Config = copy(pipeline = pipeline)

  private fun copy(pipeline: Media3Pipeline = this.pipeline): Media3Config = Media3Config(pipeline)
}
