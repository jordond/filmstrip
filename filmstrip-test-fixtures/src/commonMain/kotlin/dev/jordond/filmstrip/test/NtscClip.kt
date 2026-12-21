package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.media.FrameRate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

public object NtscClip {
  public const val FILE_NAME: String = "ntsc_2997.mp4"

  public val RATE: FrameRate = FrameRate.ntsc(30)

  public const val FRAMES: Int = 59

  public val DURATION: Duration = 2.seconds
}
