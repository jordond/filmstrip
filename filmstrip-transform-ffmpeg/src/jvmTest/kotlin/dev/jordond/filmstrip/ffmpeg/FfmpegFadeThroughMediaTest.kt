package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.color.invert
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.Yuv420Frame
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegFadeThroughMediaTest {
  private val fixture = FfmpegExportFixture()
  private val rate = FrameRate.of(RATE)
  private val spec = ExportSpec().withFrameRate(rate)

  @Test
  fun `a fade through a colour mixes each side toward the colour and leaves the clips untouched outside`() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1.seconds)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(grey.absolutePath))
          clip(
            MediaSource.ofPath(grey.absolutePath),
          ) { transitionIn(TransitionKind.FadeThrough(MAGENTA), 800.milliseconds) }
        }

      val read = exportedFrames(composition)

      read.frames.size shouldBe 2 * RATE
      val clip = read.codesAt(5)
      val colour = read.codesAt(24)
      assertSeparated(clip, colour)
      listOf(14, 35).forEach { slot -> assertNear(read.codesAt(slot), clip, READ_TOLERANCE, "slot $slot is the clip") }
      val out = 15..24L
      val into = 25..34L
      listOf(17, 21).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(clip, colour, progressAt(slot, out)), READ_TOLERANCE, "out slot $slot")
      }
      listOf(27, 31).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(colour, clip, progressAt(slot, into)), READ_TOLERANCE, "in slot $slot")
      }
    }

  @Test
  fun `a composition effect leaves the colour of a fade through as authored`() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1.seconds)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(grey.absolutePath))
          clip(
            MediaSource.ofPath(grey.absolutePath),
          ) { transitionIn(TransitionKind.FadeThrough(MAGENTA), 800.milliseconds) }
          effects { invert() }
        }

      val read = exportedFrames(composition)

      val authored = authoredCodes(MAGENTA)
      assertNear(read.codesAt(24), authored, AUTHORED_TOLERANCE, "the pure colour slot")
      val clip = read.codesAt(5)
      val out = 15..24L
      assertNear(
        read.codesAt(21),
        mixed(clip, authored, progressAt(21, out)),
        AUTHORED_TOLERANCE,
        "a middle slot mixes the graded clip toward the authored colour",
      )
    }

  @Test
  fun `a letterboxed clip's bar fades by the same figure as its picture`() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1200.milliseconds)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(grey.absolutePath)) {
            effects { crop(AspectRatio.Portrait, fit = Fit.Contain) }
            transitionOut(TransitionKind.FadeThrough(MAGENTA), 800.milliseconds)
          }
          fill(Fill.Solid(ArgbColor.White))
        }

      val read = exportedFrames(composition)

      val bar = Probe(read.size.width / 2, 2)
      val picture = Probe(read.size.width / 2, read.size.height / 2)
      val out = 20..29L
      listOf(bar, picture).forEach { probe ->
        val clip = read.codesAt(5, probe)
        val colour = read.codesAt(29, probe)
        assertSeparated(clip, colour)
        listOf(22, 26).forEach { slot ->
          assertNear(
            read.codesAt(slot, probe),
            mixed(clip, colour, progressAt(slot, out)),
            READ_TOLERANCE,
            "$probe slot $slot",
          )
        }
      }
    }

  @Test
  fun `a first clip dissolves from the fill and a last clip dissolves to it`() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1200.milliseconds)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(grey.absolutePath)) {
            transitionIn(TransitionKind.Dissolve, 400.milliseconds)
            transitionOut(TransitionKind.Dissolve, 400.milliseconds)
          }
          fill(Fill.Solid(MAGENTA))
        }

      val read = exportedFrames(composition)

      val clip = read.codesAt(15)
      val colour = read.codesAt(29)
      assertSeparated(clip, colour)
      val into = 0..9L
      val out = 20..29L
      listOf(2, 6).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(colour, clip, progressAt(slot, into)), READ_TOLERANCE, "in slot $slot")
      }
      listOf(22, 26).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(clip, colour, progressAt(slot, out)), READ_TOLERANCE, "out slot $slot")
      }
      assertNear(colour, authoredCodes(MAGENTA), AUTHORED_TOLERANCE, "the last frame is the fill")
    }

  @Test
  fun `a last clip's fade through plays over its tail and ends on the colour`() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1200.milliseconds)
      val composition =
        compositionOf {
          clip(
            MediaSource.ofPath(grey.absolutePath),
          ) { transitionOut(TransitionKind.FadeThrough(MAGENTA), 800.milliseconds) }
        }

      val read = exportedFrames(composition)

      read.frames.size shouldBe 30
      val clip = read.codesAt(5)
      val colour = read.codesAt(29)
      assertSeparated(clip, colour)
      assertNear(colour, authoredCodes(MAGENTA), AUTHORED_TOLERANCE, "the last frame is the colour")
      assertNear(read.codesAt(19), clip, READ_TOLERANCE, "the slot before the tail")
      val out = 20..29L
      listOf(22, 26).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(clip, colour, progressAt(slot, out)), READ_TOLERANCE, "tail slot $slot")
      }
    }

  @Test
  fun `a trailing plain solid folds into the colour the last clip fades to`() =
    runTest(timeout = TIMEOUT) {
      val grey = greyClip(1.seconds)
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(grey.absolutePath))
          solid(MAGENTA, 400.milliseconds) { transitionIn(TransitionKind.Dissolve, 400.milliseconds) }
        }

      val read = exportedFrames(composition)

      read.frames.size shouldBe RATE
      val clip = read.codesAt(5)
      val colour = read.codesAt(RATE - 1)
      assertSeparated(clip, colour)
      assertNear(colour, authoredCodes(MAGENTA), AUTHORED_TOLERANCE, "the last frame is the colour")
      val out = 15..24L
      listOf(17, 21).forEach { slot ->
        assertNear(read.codesAt(slot), mixed(clip, colour, progressAt(slot, out)), READ_TOLERANCE, "slot $slot")
      }
    }

  private fun progressAt(
    slot: Int,
    slots: LongRange,
  ): Double = transitionProgressAt(slot.toLong(), slots, Easing.Linear)

  private fun mixed(
    from: Codes,
    to: Codes,
    progress: Double,
  ): Codes =
    Codes(
      dissolvedCode(from.y, to.y, progress),
      dissolvedCode(from.cb, to.cb, progress),
      dissolvedCode(from.cr, to.cr, progress),
    )

  private fun assertNear(
    read: Codes,
    expected: Codes,
    tolerance: Int,
    what: String,
  ) {
    withClue("$what read $read against $expected") {
      listOf(read.y - expected.y, read.cb - expected.cb, read.cr - expected.cr).forEach {
        (abs(it) <= tolerance) shouldBe true
      }
    }
  }

  private fun assertSeparated(
    clip: Codes,
    colour: Codes,
  ) {
    withClue("a wrong weight of a tenth must miss by more than twice the read tolerance: $clip against $colour") {
      listOf(clip.y - colour.y, clip.cb - colour.cb, clip.cr - colour.cr).forEach {
        (abs(it) * SLOT_WEIGHT_STEP).roundToInt() shouldBeGreaterThan 2 * READ_TOLERANCE
      }
    }
  }

  private suspend fun exportedFrames(composition: Composition): Frames {
    val plan = fixture.plannedRun(composition, spec)
    val output = File.createTempFile("filmstrip-fade-through", ".mp4").also { it.delete() }
    fixture.exported(plan, output)
    val size = plan.output.size
    val frame = size.width * size.height * 3 / 2
    val bytes = decoded(output)
    output.delete()
    val frames =
      List(bytes.size / frame) {
        Yuv420Frame(
          size.width,
          size.height,
          bytes.copyOfRange(
            it * frame,
            (it + 1) * frame,
          ),
        )
      }
    return Frames(size, frames)
  }

  private fun decoded(file: File): ByteArray {
    val process =
      ProcessBuilder(
        hostFfmpeg,
        "-hide_banner",
        "-loglevel",
        "error",
        "-i",
        file.absolutePath,
        "-fps_mode",
        "passthrough",
        "-pix_fmt",
        "yuv420p",
        "-f",
        "rawvideo",
        "-",
      ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val bytes = process.inputStream.readBytes()
    process.waitFor() shouldBe 0
    return bytes
  }

  private fun greyClip(length: Duration): File {
    val target = File.createTempFile("filmstrip-grey", ".mp4")
    val seconds = length.toDouble(DurationUnit.SECONDS)
    val picture = "color=c=0x808080:s=${CLIP_SIZE.width}x${CLIP_SIZE.height}:r=$RATE:d=$seconds,format=yuv420p"
    val process =
      ProcessBuilder(
        hostFfmpeg,
        "-y",
        "-hide_banner",
        "-loglevel",
        "error",
        "-f",
        "lavfi",
        "-i",
        picture,
        "-c:v",
        "libx264",
        "-pix_fmt",
        "yuv420p",
        target.absolutePath,
      ).redirectErrorStream(true).start()
    val log = process.inputStream.readAllBytes().decodeToString()
    withClue("ffmpeg could not write the grey clip: $log") { process.waitFor() shouldBe 0 }
    return target
  }

  private fun authoredCodes(color: ArgbColor): Codes {
    val red = (color.argb shr 16) and 0xFF
    val green = (color.argb shr 8) and 0xFF
    val blue = color.argb and 0xFF
    return Codes(
      (16 + 0.18259 * red + 0.61423 * green + 0.06201 * blue).roundToInt(),
      (128 - 0.10064 * red - 0.33857 * green + 0.43922 * blue).roundToInt(),
      (128 + 0.43922 * red - 0.39894 * green - 0.04027 * blue).roundToInt(),
    )
  }

  private data class Codes(
    val y: Int,
    val cb: Int,
    val cr: Int,
  )

  private data class Probe(
    val x: Int,
    val y: Int,
  )

  private class Frames(
    val size: Size,
    val frames: List<Yuv420Frame>,
  ) {
    fun codesAt(
      slot: Int,
      probe: Probe = Probe(size.width / 2, size.height / 2),
    ): Codes {
      val frame = frames[slot]
      return Codes(
        frame.luma(probe.x, probe.y),
        frame.cb(probe.x / 2, probe.y / 2),
        frame.cr(probe.x / 2, probe.y / 2),
      )
    }
  }

  private companion object {
    const val RATE = 25
    val MAGENTA = ArgbColor(0xFFFF00FF.toInt())
    val CLIP_SIZE = Size(320, 192)
    const val READ_TOLERANCE = 2
    const val AUTHORED_TOLERANCE = 4
    const val SLOT_WEIGHT_STEP = 0.1
  }
}
