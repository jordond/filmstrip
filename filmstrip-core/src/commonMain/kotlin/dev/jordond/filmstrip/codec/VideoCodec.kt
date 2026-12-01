package dev.jordond.filmstrip.codec

import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * A video codec filmstrip can produce, whether by asking a device's hardware encoder for it or by
 * copying it across from a source untouched.
 *
 * H.264 is encodable everywhere and HEVC almost everywhere. VP9 is a browser encode target too.
 * The rest are never an encode target on any backend today and only ever reach an output by copy.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface VideoCodec {
  /**
   * Let filmstrip choose, preferring the source's codec when the device can encode it.
   */
  public data object Auto : VideoCodec

  /**
   * Encode with the first clip's own codec when the device can, otherwise fall back through the same order as [Auto]
   * and report the fallback. A composition with no source codec to name, such as one of only stills, takes that order
   * with nothing reported. Unlike any other named codec it does not block a stream copy.
   */
  public data object MatchSource : VideoCodec

  /**
   * H.264, also known as AVC.
   */
  public data object H264 : VideoCodec

  /**
   * HEVC, also known as H.265.
   */
  public data object Hevc : VideoCodec

  /**
   * VP9. Browser encoders report it slightly more often than H.264, and no mobile backend offers
   * it today.
   */
  public data object Vp9 : VideoCodec

  /**
   * VP8. No backend encodes it, so it only ever reaches an output by copy.
   */
  public data object Vp8 : VideoCodec

  /**
   * AV1. No backend encodes it, so it only ever reaches an output by copy.
   */
  public data object Av1 : VideoCodec

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [VideoCodec]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : VideoCodec

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<VideoCodec> = listOf(Auto, MatchSource, H264, Hevc, Vp9, Vp8, Av1)
  }
}
