@file:OptIn(ExperimentalObjCRefinement::class)

package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * Which media streams a track contributes to the output.
 *
 * A music bed is [Audio], and anything read straight from a camera roll is [AudioAndVideo]. Only the primary track
 * may carry video, so a later track set to [Video] or [AudioAndVideo] is refused at plan time. Selecting one here
 * drops the other before mixing, rather than muting it.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface TrackContent {
  /**
   * Returns this member's arm of [TrackContentArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): TrackContentArm

  /**
   * Audio only. Video from these clips is never decoded.
   */
  public data object Audio : TrackContent {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): TrackContentArm = TrackContentArm.Audio
  }

  /**
   * Video only. Audio from these clips is never decoded.
   */
  public data object Video : TrackContent {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): TrackContentArm = TrackContentArm.Video
  }

  /**
   * Both, which is what a plain video clip contributes.
   */
  public data object AudioAndVideo : TrackContent {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): TrackContentArm = TrackContentArm.AudioAndVideo
  }

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<TrackContent> = listOf(Audio, Video, AudioAndVideo)
  }
}

/**
 * The sealed view of [TrackContent] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [TrackContent] with the same name and is reached through [TrackContent.arm]. It shares
 * no supertype with [TrackContent], so a consumer's list of members still infers [TrackContent].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface TrackContentArm {
  /**
   * The arm of [TrackContent.Audio].
   */
  @InternalFilmstripApi
  public data object Audio : TrackContentArm

  /**
   * The arm of [TrackContent.Video].
   */
  @InternalFilmstripApi
  public data object Video : TrackContentArm

  /**
   * The arm of [TrackContent.AudioAndVideo].
   */
  @InternalFilmstripApi
  public data object AudioAndVideo : TrackContentArm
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
    when (arm()) {
      TrackContentArm.Audio -> true
      TrackContentArm.Video -> false
      TrackContentArm.AudioAndVideo -> true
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
    when (arm()) {
      TrackContentArm.Audio -> false
      TrackContentArm.Video -> true
      TrackContentArm.AudioAndVideo -> true
    }
