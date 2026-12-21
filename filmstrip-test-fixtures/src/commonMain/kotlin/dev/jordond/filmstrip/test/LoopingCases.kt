package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.edit.TimeRange
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

public object LoopingCases {
  private val BED_FROM = 200.milliseconds
  private val BED_TO = 1_900.milliseconds
  private val LOUD_FROM = Duration.ZERO
  private val LOUD_TO = 1_100.milliseconds
  private val QUIET_FROM = 1_400.milliseconds
  private val QUIET_TO = 2_300.milliseconds
  private val VIDEO_FROM = 100.milliseconds
  private val VIDEO_TO = 1_600.milliseconds

  public val PRIMARY_RUN: Duration = 7_300.milliseconds

  public val BED_TRIM: TimeRange = TimeRange.of(BED_FROM, BED_TO)

  public val BED_LENGTHS: List<Duration> = listOf(BED_TO - BED_FROM)

  public val BED_START: Duration = 700.milliseconds

  public val TRACK_FADE: Duration = 3_000.milliseconds

  public val BEFORE_BED: Duration = 300.milliseconds

  public val BED_READINGS: List<Reading> =
    listOf(
      Reading(pass = 0, into = 750.milliseconds),
      Reading(pass = 1, into = 550.milliseconds),
      Reading(pass = 2, into = 400.milliseconds),
      Reading(pass = 3, into = 1_100.milliseconds),
    )

  public val PAIR_START: Duration = 500.milliseconds

  public val LOUD_TRIM: TimeRange = TimeRange.of(LOUD_FROM, LOUD_TO)

  public val QUIET_TRIM: TimeRange = TimeRange.of(QUIET_FROM, QUIET_TO)

  public val PAIR_LENGTHS: List<Duration> = listOf(LOUD_TO - LOUD_FROM, QUIET_TO - QUIET_FROM)

  public const val QUIET_VOLUME: Float = 0.4f

  public val PAIR_READINGS: List<Reading> =
    listOf(
      Reading(pass = 2, into = 500.milliseconds),
      Reading(pass = 3, into = 600.milliseconds),
      Reading(pass = 5, into = 500.milliseconds),
      Reading(pass = 6, into = 500.milliseconds),
    )

  public val VIDEO_TRIM: TimeRange = TimeRange.of(VIDEO_FROM, VIDEO_TO)

  public val VIDEO_LENGTHS: List<Duration> = listOf(VIDEO_TO - VIDEO_FROM)

  public val UNDERLAY_RUN: Duration = 5_300.milliseconds

  public val VIDEO_READINGS: List<Reading> =
    listOf(
      Reading(pass = 2, into = 400.milliseconds),
      Reading(pass = 3, into = 400.milliseconds),
    )

  public data class Reading(
    public val pass: Int,
    public val into: Duration,
  )
}
