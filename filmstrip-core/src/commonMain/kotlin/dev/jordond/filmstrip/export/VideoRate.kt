package dev.jordond.filmstrip.export

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.Bitrate

/**
 * How an export picks its video bitrate, which [OutputFormat.bitrate] reports once the plan resolves it.
 */
public sealed interface VideoRate {
  /**
   * Leaves the rate to filmstrip. A transcode runs at [VideoQuality.High], and a stream copy keeps the source's own
   * rate, so this is the only choice that leaves a copy open.
   */
  public data object Auto : VideoRate

  /**
   * Picks the rate from [tier], scaled to the output's frame size, codec and frame rate. It blocks a stream copy.
   *
   * @property tier The quality tier to resolve a bitrate from.
   */
  @Poko
  public class Quality(
    public val tier: VideoQuality,
  ) : VideoRate

  /**
   * Aims for [bitrate] as given, clamped only to the most the encoder takes. It blocks a stream copy.
   *
   * @property bitrate The video bitrate to aim for.
   * @throws IllegalArgumentException when [bitrate] is zero or less.
   */
  @Poko
  public class Fixed(
    public val bitrate: Bitrate,
  ) : VideoRate {
    init {
      require(bitrate.bitsPerSecond > 0) { "A fixed video bitrate has to be positive, got $bitrate." }
    }
  }

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [VideoRate] needs an
   * `else`.
   */
  @InternalFilmstripApi
  public class Unlisted private constructor() : VideoRate
}
