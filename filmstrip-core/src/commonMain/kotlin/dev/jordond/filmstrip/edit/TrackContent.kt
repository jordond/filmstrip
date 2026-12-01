package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.internal.unlisted

/**
 * Which media streams a track contributes to the output.
 *
 * A music bed is [Audio], and anything read straight from a camera roll is [AudioAndVideo]. Only the primary track
 * may carry video, so a later track set to [Video] or [AudioAndVideo] is refused at plan time. Selecting one here
 * drops the other before mixing, rather than muting it.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface TrackContent {
  /**
   * Audio only. Video from these clips is never decoded.
   */
  public data object Audio : TrackContent

  /**
   * Video only. Audio from these clips is never decoded.
   */
  public data object Video : TrackContent

  /**
   * Both, which is what a plain video clip contributes.
   */
  public data object AudioAndVideo : TrackContent

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [TrackContent]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : TrackContent

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<TrackContent> = listOf(Audio, Video, AudioAndVideo)
  }
}

/**
 * Whether a track with this content contributes its audio to the output.
 *
 * Planner and backends read this rather than comparing against a member, so a new kind does not build until it says
 * what it carries.
 */
@InternalFilmstripApi
public val TrackContent.carriesAudio: Boolean
  get() =
    when (this) {
      TrackContent.Audio -> true
      TrackContent.Video -> false
      TrackContent.AudioAndVideo -> true
      TrackContent.Unlisted -> unlisted()
    }

/**
 * Whether a track with this content contributes its video to the output.
 *
 * Planner and backends read this rather than comparing against a member, so a new kind does not build until it says
 * what it carries.
 */
@InternalFilmstripApi
public val TrackContent.carriesVideo: Boolean
  get() =
    when (this) {
      TrackContent.Audio -> false
      TrackContent.Video -> true
      TrackContent.AudioAndVideo -> true
      TrackContent.Unlisted -> unlisted()
    }
