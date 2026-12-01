package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportEngine
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/**
 * What the browser export suites share: the fixtures they export, the exports themselves and the readings
 * taken from what was written.
 */
abstract class BrowserExportCase {
  /**
   * Exports a clip of [clipFrames] frames at [frameRate] behind a gap of [start], then checks the file holds the fill
   * on every slot the grid puts in front of the start and the clip on every slot after, one frame to a slot. The gap
   * and the clip are each read in their middle, since a file that dropped the gap still opens and closes on a frame.
   */
  internal suspend fun assertOpensOnTheFill(
    start: Duration,
    frameRate: FrameRate = FrameRate.of(LATE_FRAME_RATE),
    clipFrames: Int = LATE_CLIP_FRAMES,
  ) {
    val bytes = makeClip(frames = clipFrames, frameRate = frameRate, color = Rgb.Green)
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(MediaSource.Bytes(bytes))), start = start)),
        audio = AudioSpec.Remove,
        fill = Fill.Solid(PURPLE_ARGB),
      )
    val engine = browserEngine()

    val resolved = engine.resolve(composition, ExportSpec()).shouldBeInstanceOf<ResolveResult.Resolved>().composition
    withClue("the slot counts here are for $frameRate fps") { resolved.output.frameRate shouldBe frameRate }
    val oneSlotUs = micros(frameRate.period)
    val clip =
      resolved.tracks
        .first()
        .clips
        .single()
    val gapFrames = outputSlotOf(clip.span.start, frameRate).toInt()
    val startUs = micros(clip.span.start)
    val frames = decodeFrames(outputOf(exportWith(engine, planWith(engine, composition))))

    withClue("a gap of $start wrote ${frames.size} frames") {
      frames.size shouldBe outputSlotOf(resolved.duration, frameRate).toInt()
    }
    frames.zipWithNext().forEach { (before, after) ->
      withClue("a frame at ${after.timestampUs}us follows one at ${before.timestampUs}us") {
        (after.timestampUs > before.timestampUs) shouldBe true
      }
    }
    val filled = frames.count { it.at(x = 0.5, y = 0.5).isNear(PURPLE_RGB) }
    withClue("a gap of $start wrote $filled frames of fill") { filled shouldBe gapFrames }

    // Each slot is drawn at the time the encoder writes, so the frames land one per slot of the grid
    // rather than bunched at the gap's opening or strung off the grid from the clip's own start.
    assertEveryFrameHoldsItsOwnSlot(frames, frameRate)

    val inGap = frames.nearestTo(startUs / 2).at(x = 0.5, y = 0.5)
    withClue("the middle of the gap was $inGap, and the fill was $PURPLE_RGB") {
      inGap.isNear(PURPLE_RGB) shouldBe true
    }
    val inClip = frames.nearestTo(micros(clip.span.start + clip.outputDuration / 2)).at(x = 0.5, y = 0.5)
    withClue("the middle of the clip was $inClip, and the clip was ${Rgb.Green}") {
      inClip.isNear(Rgb.Green) shouldBe true
    }

    val opening = frames.firstOrNull { it.at(x = 0.5, y = 0.5).isNear(Rgb.Green) }.shouldNotBeNull()
    withClue("the clip opened at ${opening.timestampUs}us, and the track starts at ${startUs}us") {
      (abs(opening.timestampUs - startUs) < oneSlotUs) shouldBe true
    }
    val endUs = frames.last().let { it.timestampUs + it.durationUs }
    withClue("the video ends at ${endUs}us, and the composition runs ${micros(resolved.duration)}us") {
      (abs(endUs - micros(resolved.duration)) < oneSlotUs) shouldBe true
    }
  }

  /**
   * Checks frame `i` of [frames] sits on slot `i` of the shared grid at [frameRate] and runs one slot, so nothing
   * landed between two slots, twice on one, or ran short of the next.
   */
  internal fun assertEveryFrameHoldsItsOwnSlot(
    frames: List<OutputFrame>,
    frameRate: FrameRate,
  ) {
    val slotUs = micros(frameRate.period)
    frames.forEachIndexed { slot, frame ->
      val opensUs = micros(outputSlotTime(slot.toLong(), frameRate))
      withClue("frame $slot landed at ${frame.timestampUs}us where its slot sits at ${opensUs}us") {
        (abs(frame.timestampUs - opensUs) < TIMESTAMP_TOLERANCE_US) shouldBe true
      }
      withClue("frame $slot runs ${frame.durationUs}us where a slot runs ${slotUs}us") {
        (abs(frame.durationUs - slotUs) < TIMESTAMP_TOLERANCE_US) shouldBe true
      }
    }
  }

  /**
   * The engine on its own, for a test that reads what the shared negotiator resolved to rather than
   * only what the facade published. One engine plans, resolves and exports, so all three answers
   * come from the same negotiation.
   */
  internal fun browserEngine(): BrowserExportEngine =
    webCodecsExportEngine(
      components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
      prober = BrowserProber(),
    )

  internal suspend fun planWith(
    engine: BrowserExportEngine,
    composition: Composition,
    spec: ExportSpec = ExportSpec(),
  ): ExportPlan =
    when (val verdict = engine.plan(composition, spec)) {
      is Verdict.Capable -> verdict.plan
      is Verdict.Degraded -> verdict.plan
      is Verdict.Incapable -> throw AssertionError("the plan was refused: ${verdict.reasons.map { it.message }}")
    }

  internal suspend fun exportWith(
    engine: BrowserExportEngine,
    plan: ExportPlan,
  ): ExportStatus.Success {
    val statuses = engine.export(plan, MediaSink.Uri("")).toList()
    val failure = statuses.filterIsInstance<ExportStatus.Failure>().firstOrNull()
    if (failure != null) throw AssertionError("the export failed: ${failure.error.message}")
    return withClue("statuses were ${statuses.map { it::class.simpleName }}") {
      (statuses.filterIsInstance<ExportStatus.Success>().singleOrNull()).shouldNotBeNull()
    }
  }

  internal fun List<OutputFrame>.nearestTo(timestampUs: Double): OutputFrame =
    minBy { abs(it.timestampUs - timestampUs) }

  internal fun micros(duration: Duration): Double = duration.toDouble(DurationUnit.MICROSECONDS)

  internal fun compositionOf(source: MediaSource): Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(source)))),
      audio = AudioSpec.Remove,
    )

  internal companion object {
    // An audio encoder writes whole frames, 1024 samples for AAC and 20 milliseconds for Opus, so two lengths can land
    // one of them apart at 48kHz either way.
    const val ENCODER_SLACK_US = 22_000.0
    const val HALF = 32
    const val STRETCHED_CONTRAST = 1.5f

    // One channel under mid grey, one over it and one on it, so a contrast has to push two apart
    // and leave the third where it was.
    val PIVOT_SPREAD = Rgb(80, 200, 128)
    const val WIDE_RED_ROWS = 8
    const val FLAT_TOLERANCE = 20
    const val HALF_DIM_TOLERANCE = 24
    const val PURPLE_ARGB = 0xFFA060C8.toInt()
    val PURPLE_RGB = Rgb(0xA0, 0x60, 0xC8)

    // Both starts sit ahead of a clip a second long at thirty frames a second. The first is on the
    // frame grid and the second falls between two slots.
    val ON_GRID_START = 600.milliseconds
    val OFF_GRID_START = 510.milliseconds
    const val LATE_CLIP_FRAMES = 30
    const val LATE_FRAME_RATE = 30

    // The encoder takes seconds and the container writes them on its own timescale, a decoded frame
    // carries whole microseconds, and the shared grid reads a slot in whole microseconds rounded down,
    // so a written time comes back a hair off the slot it was handed.
    const val TIMESTAMP_TOLERANCE_US = 1.0
    const val RATE_TOLERANCE = 2f
    const val RAMP_STEP = 4
    const val TRIM_START_FRAME = 30

    // A copy carries whole packets, and an audio packet is a few milliseconds either way of where
    // a frame boundary falls.
    const val TRACK_SKEW_TOLERANCE_US = 60_000.0
    const val CONTEXT_CHURN = 24
    val AUDIO_ONLY_DURATION = 1.seconds
  }
}
