@file:OptIn(ExperimentalObjCRefinement::class)

package dev.jordond.filmstrip.codec

import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * A video codec filmstrip can produce, whether by asking a device's hardware encoder for it or by
 * copying it across from a source untouched.
 *
 * H.264 is encodable everywhere and HEVC almost everywhere. VP9 is a browser encode target too.
 * The rest are never an encode target on any backend today and only ever reach an output by copy.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface VideoCodec {
  /**
   * Returns this member's arm of [VideoCodecArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): VideoCodecArm

  /**
   * Let filmstrip choose, preferring the source's codec when the device can encode it.
   */
  public data object Auto : VideoCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): VideoCodecArm = VideoCodecArm.Auto
  }

  /**
   * Encode with the first clip's own codec when the device can, otherwise fall back through the same order as [Auto]
   * and report the fallback. A composition with no source codec to name, such as one of only stills, takes that order
   * with nothing reported. Unlike any other named codec it does not block a stream copy.
   */
  public data object MatchSource : VideoCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): VideoCodecArm = VideoCodecArm.MatchSource
  }

  /**
   * H.264, also known as AVC.
   */
  public data object H264 : VideoCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): VideoCodecArm = VideoCodecArm.H264
  }

  /**
   * HEVC, also known as H.265.
   */
  public data object Hevc : VideoCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): VideoCodecArm = VideoCodecArm.Hevc
  }

  /**
   * VP9. Browser encoders report it slightly more often than H.264, and no mobile backend offers
   * it today.
   */
  public data object Vp9 : VideoCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): VideoCodecArm = VideoCodecArm.Vp9
  }

  /**
   * VP8. No backend encodes it, so it only ever reaches an output by copy.
   */
  public data object Vp8 : VideoCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): VideoCodecArm = VideoCodecArm.Vp8
  }

  /**
   * AV1. No backend encodes it, so it only ever reaches an output by copy.
   */
  public data object Av1 : VideoCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): VideoCodecArm = VideoCodecArm.Av1
  }

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<VideoCodec> = listOf(Auto, MatchSource, H264, Hevc, Vp9, Vp8, Av1)
  }
}

/**
 * The sealed view of [VideoCodec] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [VideoCodec] with the same name and is reached through [VideoCodec.arm]. It shares no
 * supertype with [VideoCodec], so a consumer's list of members still infers [VideoCodec].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface VideoCodecArm {
  /**
   * The arm of [VideoCodec.Auto].
   */
  @InternalFilmstripApi
  public data object Auto : VideoCodecArm

  /**
   * The arm of [VideoCodec.MatchSource].
   */
  @InternalFilmstripApi
  public data object MatchSource : VideoCodecArm

  /**
   * The arm of [VideoCodec.H264].
   */
  @InternalFilmstripApi
  public data object H264 : VideoCodecArm

  /**
   * The arm of [VideoCodec.Hevc].
   */
  @InternalFilmstripApi
  public data object Hevc : VideoCodecArm

  /**
   * The arm of [VideoCodec.Vp9].
   */
  @InternalFilmstripApi
  public data object Vp9 : VideoCodecArm

  /**
   * The arm of [VideoCodec.Vp8].
   */
  @InternalFilmstripApi
  public data object Vp8 : VideoCodecArm

  /**
   * The arm of [VideoCodec.Av1].
   */
  @InternalFilmstripApi
  public data object Av1 : VideoCodecArm
}
