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

@OptIn(ExperimentalForeignApi::class)
abstract class AppleExportCase {
  internal val filmstrip = Filmstrip { avFoundationBackend() }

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

      val statuses = filmstrip.export(composition, spec, MediaSink.ofPath(output)).toList()
      when (val finished = statuses.last()) {
        is ExportStatus.Failure -> error(finished.error.message)
        else -> finished.shouldBeInstanceOf<ExportStatus.Success>().info
      }
    }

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

  internal fun spreadOf(frame: FrameProbe): Int {
    val samples =
      (0 until PICTURE_GRID).flatMap { row ->
        (0 until PICTURE_GRID).map { column ->
          luminance(frame.at((column + HALF) / PICTURE_GRID, (row + HALF) / PICTURE_GRID))
        }
      }
    return samples.max() - samples.min()
  }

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

  internal fun photoFile(): String = photoFixture("filmstrip-apple-export-photo", PHOTO_SIZE, PHOTO_COLOR)

  internal fun temporaryPath(name: String): String = TestScratch.directory + "filmstrip-apple-$name.mp4"

  internal fun remove(path: String) {
    NSFileManager.defaultManager.removeItemAtPath(path, error = null)
  }

  internal companion object {
    val TIMEOUT = 2.seconds * 60
    val BLACK = Triple(0, 0, 0)

    val PHOTO = 1.seconds
    const val MIDDLE = 0.4
    val PHOTO_SIZE = Size(640, 360)

    val PHOTO_COLOR = Triple(0x66, 0x99, 0xCC)

    const val OUTPUT_FRAME_RATE = 30.0

    const val PICTURE_SPREAD_FLOOR = 0.5f

    const val PICTURE_GRID = 8
    const val HALF = 0.5f

    const val OFF_GRID_RATE = 25
    const val OFF_GRID_FRAMES = 26
    val OFF_GRID_END = 1_030.milliseconds
    val OFF_GRID_RUN = 3_090.milliseconds

    const val SHORT_FRAMES = 25
    val SHORT_PICTURE = 1.seconds
    val SHORT_SOUND = 1_005.milliseconds
    val SHORT_START = 19.milliseconds

    const val SD_RATE = 30
    const val SD_CLIP_FRAMES = 30
    const val SD_LONG_RUN_CLIPS = 20
  }
}
