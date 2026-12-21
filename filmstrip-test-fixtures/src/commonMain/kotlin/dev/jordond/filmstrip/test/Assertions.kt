package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.codec.Bitrate
import kotlin.test.fail

public fun assertFramesSimilar(
  expected: TestFrame,
  actual: TestFrame,
  minPsnrDb: Double = DEFAULT_MIN_PSNR_DB,
  minSsim: Double = DEFAULT_MIN_SSIM,
  message: String? = null,
) {
  val comparison = compareFrames(expected, actual)
  if (comparison.psnrDb >= minPsnrDb && comparison.ssim >= minSsim) return

  fail(
    buildString {
      if (message != null) {
        append(message)
        append(": ")
      }
      append("frames differ beyond tolerance. ")
      append(comparison)
      append(" (needed PSNR >= $minPsnrDb dB and SSIM >= $minSsim).")
    },
  )
}

public fun assertFramesDiffer(
  expected: TestFrame,
  actual: TestFrame,
  minPsnrDb: Double = DEFAULT_MIN_PSNR_DB,
  minSsim: Double = DEFAULT_MIN_SSIM,
  message: String? = null,
) {
  val comparison = compareFrames(expected, actual)
  if (comparison.psnrDb < minPsnrDb || comparison.ssim < minSsim) return

  fail(
    buildString {
      if (message != null) {
        append(message)
        append(": ")
      }
      append("frames were expected to differ but matched. ")
      append(comparison)
    },
  )
}

public const val DEFAULT_MIN_PSNR_DB: Double = 40.0

public const val DEFAULT_MIN_SSIM: Double = 0.995

public val PREVIEW_PARITY_EXPORT_BITRATE: Bitrate = Bitrate.mbps(8)
