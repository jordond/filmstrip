package dev.jordond.filmstrip.codec

/**
 * A video codec filmstrip can produce, whether by asking a device's hardware encoder for it or by
 * copying it across from a source untouched.
 *
 * H.264 is the codec every backend can write and HEVC nearly every one. VP9, VP8 and AV1 are written by the backends
 * whose encoders carry them, and any of the codecs here can also be copied across from a source untouched.
 */
public enum class VideoCodec {
  /**
   * Let filmstrip choose, preferring the source's codec when the device can encode it.
   */
  Auto,

  /**
   * Encode with the first clip's own codec when the device can, otherwise fall back through the same order as [Auto]
   * and report the fallback. A composition with no source codec to name, such as one of only stills, takes that order
   * with nothing reported. Unlike any other named codec it does not block a stream copy.
   */
  MatchSource,

  /**
   * H.264, also known as AVC.
   */
  H264,

  /**
   * HEVC, also known as H.265.
   */
  Hevc,

  /**
   * VP9. MP4 and WebM carry it, MOV does not.
   * An export with no container asked writes MP4.
   */
  Vp9,

  /**
   * VP8. MP4 and MOV do not carry it, so an export that writes it writes WebM.
   * WebM holds Opus or Vorbis audio beside it.
   */
  Vp8,

  /**
   * AV1. MP4 and WebM carry it, MOV does not.
   * An export with no container asked writes MP4.
   */
  Av1,
}
