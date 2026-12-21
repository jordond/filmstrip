package dev.jordond.filmstrip.ffmpeg.hdr

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.ffmpeg.internal.hdrEncoder
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_HDR_SPEC
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.extentIn
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.ffmpeg.support.moveSlotsOf
import dev.jordond.filmstrip.ffmpeg.support.offsetAt
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegSlideVideotoolboxMediaTest {
  private val fixture = FfmpegExportFixture()
  private val frames = FilterFrames()
  private val spec = COLOR_READ_HDR_SPEC.withFrameRate(FrameRate.of(RATE))

  @Test
  fun `a slide on a kept grade written through hevc_videotoolbox seams at the shared offset`() =
    runTest(timeout = TIMEOUT) {
      val encoder =
        fixture.filmstrip
          .capabilities()
          .shouldBeInstanceOf<CapabilitiesResult.Success>()
          .capabilities.video
          .hdrEncoder()
          ?.name
      if (encoder != VIDEOTOOLBOX) return@runTest

      val earlier = MediaSource.ofPath(flatClip(EARLIER_CODE).absolutePath)
      val later = MediaSource.ofPath(flatClip(LATER_CODE).absolutePath)
      val from = TransitionEdge.Start
      val composition =
        compositionOf {
          clip(earlier)
          clip(later) { transitionIn(TransitionKind.Slide(from), WINDOW) }
        }
      val window =
        frames.engine
          .resolve(composition, spec)
          .shouldBeInstanceOf<ResolveResult.Resolved>()
          .composition.tracks
          .first()
          .clips[1]
          .transitionIn
          .shouldNotBeNull()
      val output = File.createTempFile("filmstrip-slide-videotoolbox", ".mp4").also { it.delete() }
      fixture.exported(fixture.plannedRun(composition, spec), output)
      val extent = from.extentIn(CLIP_SIZE)
      val slots = moveSlotsOf(window, extent)

      listOf(slots.even, slots.odd).forEach { slot ->
        val offset = offsetAt(window, slot, extent)
        val columns = columnMeans(output, slot)
        val seam = columns.indexOfFirst { it < MIDDLE_CODE }
        withClue("slot $slot at offset $offset: column means ${columns.slice(offset - 3..offset + 2)}") {
          seam shouldBe offset
          columns.indices
            .filter { abs(it - offset) > SEAM_MARGIN }
            .maxOf { abs(columns[it] - if (it < offset) LATER_CODE else EARLIER_CODE) } shouldBeLessThanOrEqual
            FLAT_TOLERANCE
        }
      }
      output.delete()
    }

  private fun columnMeans(
    path: File,
    slot: Long,
  ): List<Int> {
    val process =
      ProcessBuilder(
        hostFfmpeg,
        "-hide_banner",
        "-loglevel",
        "error",
        "-i",
        path.absolutePath,
        "-vf",
        "select=eq(n\\,$slot)",
        "-fps_mode",
        "passthrough",
        "-frames:v",
        "1",
        "-f",
        "rawvideo",
        "-pix_fmt",
        "yuv420p10le",
        "-",
      ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val bytes = process.inputStream.readAllBytes()
    process.waitFor()
    withClue("ffmpeg decoded ${bytes.size} bytes for slot $slot") {
      bytes.size shouldBe CLIP_SIZE.width * CLIP_SIZE.height * 3
    }
    val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return (0 until CLIP_SIZE.width).map { x ->
      val sum = (0 until CLIP_SIZE.height).sumOf { y -> samples.get(y * CLIP_SIZE.width + x).toInt() and SAMPLE_MASK }
      (sum + CLIP_SIZE.height / 2) / CLIP_SIZE.height
    }
  }

  private fun flatClip(code: Int): File {
    val target = File.createTempFile("filmstrip-flat", ".mkv").also { it.deleteOnExit() }
    val picture =
      "color=c=black:s=${CLIP_SIZE.width}x${CLIP_SIZE.height}:r=$RATE:d=1," +
        "format=yuv420p10le,geq=lum='$code':cb='512':cr='512'," +
        "setparams=range=tv:color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc"
    val command =
      listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", picture) +
        listOf("-c:v", "ffv1", "-pix_fmt", "yuv420p10le", target.absolutePath)
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    val log = process.inputStream.readAllBytes().decodeToString()
    withClue("ffmpeg could not write the flat clip: $log") { process.waitFor() shouldBe 0 }
    return target
  }

  private companion object {
    const val VIDEOTOOLBOX = "hevc_videotoolbox"
    const val RATE = 25
    const val EARLIER_CODE = 300
    const val LATER_CODE = 700
    const val MIDDLE_CODE = (EARLIER_CODE + LATER_CODE) / 2
    const val FLAT_TOLERANCE = 6
    const val SEAM_MARGIN = 4
    const val SAMPLE_MASK = 0xFFFF
    val WINDOW = 480.milliseconds
    val CLIP_SIZE = Size(320, 192)
  }
}
