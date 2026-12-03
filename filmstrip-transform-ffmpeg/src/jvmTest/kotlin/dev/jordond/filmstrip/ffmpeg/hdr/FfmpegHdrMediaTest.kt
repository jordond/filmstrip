package dev.jordond.filmstrip.ffmpeg.hdr

import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.geometry.rotate
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.FfmpegConfig
import dev.jordond.filmstrip.ffmpeg.internal.lowering.canToneMap
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessRunner
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainLocator
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.hostFfprobe
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test

class FfmpegHdrMediaTest {
  private val fixture = FfmpegExportFixture()

  private suspend fun canToneMap(): Boolean {
    val result = ToolchainLocator(FfmpegConfig(), ProcessRunner()).toolchain()
    return result is ToolchainResult.Available && canToneMap(result.toolchain)
  }

  @Test
  fun `keeps an hdr grade through a re-encode`() =
    runTest(timeout = TIMEOUT) {
      val output = File.createTempFile("filmstrip-hdr", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.ofPath(fixture.hdr.absolutePath)) { effects { rotate(90) } } }
      val spec = ExportSpec(hdr = HdrMode.KeepHdr)

      val plan =
        fixture.filmstrip
          .plan(composition, spec)
          .shouldBeInstanceOf<Verdict.Capable>()
          .plan
      plan.path shouldBe ExportPath.Transcode
      plan.output.videoCodec shouldBe VideoCodec.Hevc

      val finished =
        fixture.filmstrip
          .export(plan, MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      colorTags(output.absolutePath) shouldBe "yuv420p10le bt2020 smpte2084 bt2020nc"

      output.delete()
    }

  @Test
  fun `tone-maps an hdr grade down to rec709 when the build can`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val composition = compositionOf { clip(MediaSource.ofPath(fixture.hdr.absolutePath)) { effects { rotate(90) } } }
      val verdict = fixture.filmstrip.plan(composition, ExportSpec(hdr = HdrMode.ToneMapToSdr))

      if (!canToneMap()) {
        withClue("a build that cannot run the tone curve has no honest tone map to offer") {
          verdict.shouldBeInstanceOf<Verdict.Incapable>()
        }
        return@runTest
      }

      val output = File.createTempFile("filmstrip-sdr", ".mp4").also { it.delete() }
      val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
      val finished =
        fixture.filmstrip
          .export(plan, MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      colorTags(output.absolutePath) shouldBe "yuv420p bt709 bt709 bt709"

      output.delete()
    }

  @Test
  fun `copies an hdr clip with its grade intact`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val output = File.createTempFile("filmstrip-hdr-copy", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.ofPath(fixture.hdr.absolutePath)) }

      val plan =
        fixture.filmstrip
          .plan(composition, ExportSpec())
          .shouldBeInstanceOf<Verdict.Capable>()
          .plan
      plan.path shouldBe ExportPath.Copy

      val finished =
        fixture.filmstrip
          .export(plan, MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      colorTags(output.absolutePath) shouldBe colorTags(fixture.hdr.absolutePath)

      output.delete()
    }

  private fun colorTags(path: String): String {
    val process =
      ProcessBuilder(
        hostFfprobe,
        "-v",
        "error",
        "-select_streams",
        "v:0",
        "-show_entries",
        "stream=pix_fmt,color_primaries,color_transfer,color_space",
        "-of",
        "default=noprint_wrappers=1",
        path,
      ).start()
    val output = process.inputReader().readText()
    process.waitFor()

    val fields =
      output
        .lineSequence()
        .mapNotNull { line -> line.split("=", limit = 2).takeIf { it.size == 2 } }
        .associate { it[0].trim() to it[1].trim() }

    return listOf("pix_fmt", "color_primaries", "color_transfer", "color_space")
      .joinToString(" ") { fields[it] ?: "unknown" }
  }
}
