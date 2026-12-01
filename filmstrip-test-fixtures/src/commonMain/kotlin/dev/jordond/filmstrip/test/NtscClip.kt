package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.media.FrameRate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The `ntsc_2997` fixture, two seconds of H.264 with AAC at 30000/1001.
 *
 * A prober reads it as [RATE], and an export at the source's own rate puts each of its [FRAMES] frames on a slot of its
 * own. The clip runs [DURATION] off its audio, a little past its last frame, so the grid holds one slot more.
 */
public object NtscClip {
  /**
   * The fixture's file name in every module that publishes it.
   */
  public const val FILE_NAME: String = "ntsc_2997.mp4"

  /**
   * The rate the clip was written at.
   */
  public val RATE: FrameRate = FrameRate.ntsc(30)

  /**
   * How many video frames the clip holds.
   */
  public const val FRAMES: Int = 59

  /**
   * How long the clip runs.
   */
  public val DURATION: Duration = 2.seconds
}
