package dev.jordond.filmstrip.avfoundation.internal.time

import dev.jordond.filmstrip.InternalFilmstripApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeRange
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreMedia.CMTimeSubtract
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal const val MEDIA_TIMESCALE: Int = 3600

internal const val NANOS_TIMESCALE: Int = 1_000_000_000

internal val MEDIA_TICK: Duration = (1.0 / MEDIA_TIMESCALE).seconds

/**
 * This duration as a [CMTime] at [MEDIA_TIMESCALE].
 *
 * Converted through microseconds. A `Double` of seconds cannot hold a tick exactly at the far end
 * of a long composition, and a tick that lands half a unit out is a span boundary that does not
 * meet its neighbour.
 */
@InternalFilmstripApi
@OptIn(ExperimentalForeignApi::class)
public fun Duration.toCMTime(): CValue<CMTime> = CMTimeMake(value = ticks(), timescale = MEDIA_TIMESCALE)

/**
 * This [CMTime] as a [Duration], with an invalid or negative time reading as zero.
 *
 * `CMTimeGetSeconds` answers `NaN` for the invalid and indefinite times AVFoundation hands back
 * from an asset it could not load, and every caller here wants a real number.
 */
@InternalFilmstripApi
@OptIn(ExperimentalForeignApi::class)
public fun CValue<CMTime>.toDuration(): Duration {
  val seconds = CMTimeGetSeconds(this)
  return if (seconds.isNaN() || seconds <= 0.0) Duration.ZERO else seconds.seconds
}

@OptIn(ExperimentalForeignApi::class)
internal fun timeRangeOf(
  start: Duration,
  duration: Duration,
): CValue<CMTimeRange> = CMTimeRangeMake(start = start.toCMTime(), duration = duration.toCMTime())

@OptIn(ExperimentalForeignApi::class)
internal fun ticksBetween(
  start: Duration,
  end: Duration,
): CValue<CMTime> = CMTimeSubtract(end.toCMTime(), start.toCMTime())

internal fun Duration.ticks(): Long {
  val micros = inWholeMicroseconds
  return (micros * MEDIA_TIMESCALE + MICROS_PER_SECOND / 2) / MICROS_PER_SECOND
}

private const val MICROS_PER_SECOND = 1_000_000L
