package dev.jordond.filmstrip.codec

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.AudioSpec

/**
 * An audio codec filmstrip can produce, whether by encoding to it or by copying it across from a
 * source untouched.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface AudioCodec {
  /**
   * Let filmstrip choose.
   */
  public data object Auto : AudioCodec

  /**
   * AAC.
   */
  public data object Aac : AudioCodec

  /**
   * Apple Lossless.
   */
  public data object Alac : AudioCodec

  /**
   * Opus. Only the browser encodes it, and every other backend reaches it by copy alone.
   */
  public data object Opus : AudioCodec

  /**
   * MP3. No backend encodes it, so it only ever reaches an output by copy.
   */
  public data object Mp3 : AudioCodec

  /**
   * FLAC. No backend encodes it, so it only ever reaches an output by copy.
   */
  public data object Flac : AudioCodec

  /**
   * Vorbis. No backend encodes it, so it only ever reaches an output by copy.
   */
  public data object Vorbis : AudioCodec

  /**
   * Write no audio track. To keep a silent track instead, see [AudioSpec].
   */
  public data object None : AudioCodec

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [AudioCodec]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : AudioCodec

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<AudioCodec> = listOf(Auto, Aac, Alac, Opus, Mp3, Flac, Vorbis, None)
  }
}
