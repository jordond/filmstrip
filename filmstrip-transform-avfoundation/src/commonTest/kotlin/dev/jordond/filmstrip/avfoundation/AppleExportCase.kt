package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.contrast
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the Apple export suites share: the fixtures they export, the exports themselves and the readings taken
 * from what was written.
 */
@OptIn(ExperimentalForeignApi::class)
abstract class AppleExportCase {
  internal val filmstrip = Filmstrip { avFoundationBackend() }

  /**
   * Exports [composition] to [output] and hands back what the written file says about itself.
   *
   * Scaling the long fixture to the spec's target height can land between two widths VideoToolbox
   * accepts, which the planner reports as an adjustment and which none of the looping tests
   * measures. That one is let through and every other kind is not.
   */
  internal suspend fun loopExported(
    composition: Composition,
    spec: ExportSpec,
    output: String,
  ): MediaInfo =
    withContext(Dispatchers.Default) {
      when (val verdict = filmstrip.plan(composition, spec)) {
        is Verdict.Incapable -> {
          error(verdict.reasons.joinToString { it.message })
        }
        is Verdict.Capable -> {
        }
        is Verdict.Degraded -> {
          withClue("the plan degraded for more than the frame: ${verdict.adjustments.map { it.message }}") {
            verdict.adjustments.all { it.kind == AdjustmentKind.ResolutionClamped }.shouldBeTrue()
          }
        }
      }

      val statuses = filmstrip.export(composition, spec, MediaSink.of(output)).toList()
      when (val finished = statuses.last()) {
        is ExportStatus.Failure -> error(finished.error.message)
        else -> finished.shouldBeInstanceOf<ExportStatus.Success>().info
      }
    }

  /**
   * Asserts [written] runs for as long as [planned], to within one frame of the output.
   *
   * A looping track that laid its last pass whole rather than cutting it overruns by the rest of
   * that pass, most of a second here, so one frame separates the two without pinning how much
   * padding the writer put at the end.
   */
  internal fun assertRunsFor(
    written: MediaInfo,
    planned: Duration,
  ) {
    val frame = 1.seconds / (written.video?.frameRate?.toDouble() ?: OUTPUT_FRAME_RATE)
    val overrun = written.duration - planned
    withClue("the file runs for ${written.duration} against the planned $planned, out by $overrun on a $frame frame") {
      (abs(overrun.inWholeMicroseconds) <= frame.inWholeMicroseconds).shouldBeTrue()
    }
  }

  /**
   * Asserts [times] holds one sample for every slot of the output frame grid at [frameRate] up to [end], each on its
   * own slot.
   */
  internal fun assertOnTheGrid(
    times: List<Duration>,
    end: Duration,
    frameRate: FrameRate,
    what: String,
  ) {
    val slots = outputSlotOf(end, frameRate)
    withClue("$what wrote ${times.size} frames where the grid holds $slots: $times") {
      times.size.toLong() shouldBe slots
    }
    times.forEachIndexed { index, time ->
      val slot = outputSlotTime(index.toLong(), frameRate)
      withClue("$what wrote frame $index at $time, off its slot at $slot: $times") {
        ((time - slot).absoluteValue <= SLOT_ROUNDING).shouldBeTrue()
      }
    }
  }

  /**
   * How far apart the lightest and darkest of a grid of samples across [frame] sit.
   *
   * A fill is one flat color and reads near nothing here, where the fixture's own pattern spans
   * most of the range, so this says whether a frame carries a picture at all. A grid rather than
   * every pixel because a few dozen points already separate a pattern from a flat color.
   */
  internal fun spreadOf(frame: FrameProbe): Int {
    val samples =
      (0 until PICTURE_GRID).flatMap { row ->
        (0 until PICTURE_GRID).map { column ->
          luminance(frame.at((column + HALF) / PICTURE_GRID, (row + HALF) / PICTURE_GRID))
        }
      }
    return samples.max() - samples.min()
  }

  /**
   * The graph an export of [composition] runs, which is where the folded gain a backend consumes
   * lives.
   *
   * Negotiated through the same engine the export goes through, so the curve read here is the curve
   * the writer was handed rather than a second fold of the same levels.
   */
  internal suspend fun resolved(
    composition: Composition,
    spec: ExportSpec,
  ): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      val engine = avFoundationExportEngine(components)
      when (val result = engine.resolve(composition, spec)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  /**
   * The flat photo the fill's contrast case draws from, written into the temporary directory once.
   */
  internal fun photoFile(): String = photoFixture("filmstrip-apple-export-photo", PHOTO_SIZE, PHOTO_COLOR)

  internal fun temporaryPath(name: String): String = TestScratch.directory + "filmstrip-apple-$name.mp4"

  internal fun remove(path: String) {
    NSFileManager.defaultManager.removeItemAtPath(path, error = null)
  }

  internal companion object {
    val TIMEOUT = 2.seconds * 60
    val BLACK = Triple(0, 0, 0)

    // The photo the contrast case lays over the fill, held long enough to read inside its span
    // rather than on either edge of it.
    val PHOTO = 1.seconds
    const val MIDDLE = 0.4
    val PHOTO_SIZE = Size(640, 360)

    // Mid-range on all three channels, so the gain moves every one of them without any running out
    // of range and clamping to the same answer a broken lowering would give.
    val PHOTO_COLOR = Triple(0x66, 0x99, 0xCC)

    // The fixtures' own rate, read only when a written file names none.
    const val OUTPUT_FRAME_RATE = 30.0

    // How much of the fixture's own range a written frame has to span to count as carrying its
    // picture. A flat fill spans almost nothing, so half is generous and still nowhere near it.
    const val PICTURE_SPREAD_FLOOR = 0.5f

    // Points across a frame's width and height, sampled at the middle of each cell.
    const val PICTURE_GRID = 8
    const val HALF = 0.5f

    // A clip written in process, 26 frames at 25 fps held until 1.030 s, so each pass of it is 25.75 slots. The audio
    // track runs the composition to three passes of it.
    const val OFF_GRID_RATE = 25
    const val OFF_GRID_FRAMES = 26
    val OFF_GRID_END = 1_030.milliseconds
    val OFF_GRID_RUN = 3_090.milliseconds

    // A clip whose picture runs 25 frames at 25 fps inside a movie its silent sound runs 5 ms longer. Laid from 19 ms,
    // just short of half a slot, its first pass rounds up to end a whole slot past the picture.
    const val SHORT_FRAMES = 25
    val SHORT_PICTURE = 1.seconds
    val SHORT_SOUND = 1_005.milliseconds
    val SHORT_START = 19.milliseconds

    // How long the bed under a held primary runs, seconds past the primary's own picture. The second ends 0.3 of a slot
    // past a slot at OFF_GRID_RATE, so the audio outlasts the last slot the video writes.
    const val SD_RATE = 30
    const val SD_CLIP_FRAMES = 30
    const val SD_LONG_RUN_CLIPS = 20
  }
}
