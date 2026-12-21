package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.test.DEFAULT_MIN_PSNR_DB
import dev.jordond.filmstrip.test.DEFAULT_MIN_SSIM
import dev.jordond.filmstrip.test.TestFrame
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

interface ClipParityBackend {
  fun createEngine(scope: CoroutineScope): PlayerEngine

  val filmstrip: Filmstrip

  val fixtureClip: MediaSource

  val frameRate: FrameRate

  suspend fun exportedSource(composition: Composition): MediaSource

  suspend fun exportFrame(
    composition: Composition,
    position: Duration,
  ): TestFrame

  val minPsnrDb: Double get() = DEFAULT_MIN_PSNR_DB

  val minSsim: Double get() = DEFAULT_MIN_SSIM

  fun minSsimAt(slot: Long): Double = minSsim

  val minSsimAfterSolid: Double get() = minSsim

  val previewReadSlack: Duration get() = Duration.ZERO

  fun comparedPart(frame: TestFrame): TestFrame = frame

  fun writtenLengthSlack(speed: Double): Duration = Duration.ZERO

  suspend fun movingSource(): MediaSource =
    exportedSource(
      Composition(listOf(Track(listOf(Clip(fixtureClip, MOVING_RUN, effects = listOf(MOVING_PAN)))))),
    )
}

internal val MOVING_RUN: TimeRange = TimeRange.of(Duration.ZERO, 1_500.milliseconds)

internal val MOVING_PAN: KenBurns =
  KenBurns(
    from = NormalizedRect(0f, 0f, 0.4f, 1f),
    to = NormalizedRect(0.6f, 0f, 1f, 1f),
    easing = Easing.Linear,
  )

internal val BASELINE_TRIM: TimeRange = TimeRange.of(200.milliseconds, 1_300.milliseconds)

internal suspend fun ClipParityBackend.assertWrittenLength(
  source: MediaSource,
  edit: Composition,
  length: Duration,
  speed: Double,
) {
  val unity = Composition(listOf(Track(listOf(Clip(source, BASELINE_TRIM)))))
  val added = writtenLengthOf(unity) - checkNotNull(unity.duration)
  val written = writtenLengthOf(edit)
  withClue("the file at $speed ran $written against a shared length of $length, and speed 1 adds $added") {
    val tolerance = frameRate.period + AAC_UNIT + writtenLengthSlack(speed)
    ((written - length - added).absoluteValue <= tolerance).shouldBeTrue()
  }
}

private suspend fun ClipParityBackend.writtenLengthOf(composition: Composition): Duration =
  filmstrip
    .probe(exportedSource(composition))
    .shouldBeInstanceOf<ProbeResult.Success>()
    .info.duration

private val AAC_UNIT = 1.seconds * 1_024 / 48_000
