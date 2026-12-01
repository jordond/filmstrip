@file:OptIn(ExperimentalObjCRefinement::class)

package dev.jordond.filmstrip.codec

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.AudioSpec
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * An audio codec filmstrip can produce, whether by encoding to it or by copying it across from a
 * source untouched.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface AudioCodec {
  /**
   * Returns this member's arm of [AudioCodecArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): AudioCodecArm

  /**
   * Let filmstrip choose.
   */
  public data object Auto : AudioCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): AudioCodecArm = AudioCodecArm.Auto
  }

  /**
   * AAC.
   */
  public data object Aac : AudioCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): AudioCodecArm = AudioCodecArm.Aac
  }

  /**
   * Apple Lossless.
   */
  public data object Alac : AudioCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): AudioCodecArm = AudioCodecArm.Alac
  }

  /**
   * Opus. Only the browser encodes it, and every other backend reaches it by copy alone.
   */
  public data object Opus : AudioCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): AudioCodecArm = AudioCodecArm.Opus
  }

  /**
   * MP3. No backend encodes it, so it only ever reaches an output by copy.
   */
  public data object Mp3 : AudioCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): AudioCodecArm = AudioCodecArm.Mp3
  }

  /**
   * FLAC. No backend encodes it, so it only ever reaches an output by copy.
   */
  public data object Flac : AudioCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): AudioCodecArm = AudioCodecArm.Flac
  }

  /**
   * Vorbis. No backend encodes it, so it only ever reaches an output by copy.
   */
  public data object Vorbis : AudioCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): AudioCodecArm = AudioCodecArm.Vorbis
  }

  /**
   * Write no audio track. To keep a silent track instead, see [AudioSpec].
   */
  public data object None : AudioCodec {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): AudioCodecArm = AudioCodecArm.None
  }

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<AudioCodec> = listOf(Auto, Aac, Alac, Opus, Mp3, Flac, Vorbis, None)
  }
}

/**
 * The sealed view of [AudioCodec] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [AudioCodec] with the same name and is reached through [AudioCodec.arm]. It shares no
 * supertype with [AudioCodec], so a consumer's list of members still infers [AudioCodec].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface AudioCodecArm {
  /**
   * The arm of [AudioCodec.Auto].
   */
  @InternalFilmstripApi
  public data object Auto : AudioCodecArm

  /**
   * The arm of [AudioCodec.Aac].
   */
  @InternalFilmstripApi
  public data object Aac : AudioCodecArm

  /**
   * The arm of [AudioCodec.Alac].
   */
  @InternalFilmstripApi
  public data object Alac : AudioCodecArm

  /**
   * The arm of [AudioCodec.Opus].
   */
  @InternalFilmstripApi
  public data object Opus : AudioCodecArm

  /**
   * The arm of [AudioCodec.Mp3].
   */
  @InternalFilmstripApi
  public data object Mp3 : AudioCodecArm

  /**
   * The arm of [AudioCodec.Flac].
   */
  @InternalFilmstripApi
  public data object Flac : AudioCodecArm

  /**
   * The arm of [AudioCodec.Vorbis].
   */
  @InternalFilmstripApi
  public data object Vorbis : AudioCodecArm

  /**
   * The arm of [AudioCodec.None].
   */
  @InternalFilmstripApi
  public data object None : AudioCodecArm
}
