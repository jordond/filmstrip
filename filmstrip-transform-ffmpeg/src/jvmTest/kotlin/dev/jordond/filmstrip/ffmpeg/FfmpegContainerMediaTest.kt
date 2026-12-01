package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.ffprobe
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

// What ffprobe names the MP4 and MOV demuxer they share.
private const val MP4_FORMAT = "mov,mp4,m4a,3gp,3g2,mj2"

/**
 * The container an export is written in, read back with ffprobe.
 */
class FfmpegContainerMediaTest {
  private val fixture = FfmpegExportFixture()

  // Every sink is named .mkv, so a muxer picked by the name would write Matroska in all three. MP4 and MOV share a
  // format name and differ in the major brand.
  @Test
  fun `writes the container the plan names whatever the sink is called`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val source = noiseClip()
      val composition =
        compositionOf {
          clip(MediaSource.of(source.absolutePath)) {
            trim(TimeRange.of(0.milliseconds, 1_000.milliseconds))
          }
        }
      val cases =
        listOf(
          Triple(null, MP4_FORMAT, "isom"),
          Triple(Container.Mov, MP4_FORMAT, "qt"),
          Triple(Container.WebM, "matroska,webm", null),
        )

      for ((container, format, brand) in cases) {
        val output = File.createTempFile("filmstrip-container", ".mkv").also { it.delete() }
        val plan = fixture.plannedRun(composition, ExportSpec(heightPx = 120, container = container))
        plan.output.container shouldBe (container ?: Container.Mp4)

        fixture.exported(plan, output)

        withClue("$container") {
          // csv quotes a value holding commas.
          probeEntries(output.absolutePath, "format=format_name").trim('"') shouldBe format
          // WebM has no brand of its own, and ffmpeg copies the source's tag into its metadata.
          if (brand != null) probeEntries(output.absolutePath, "format_tags=major_brand").trim() shouldBe brand
        }
        if (container == Container.WebM) {
          probeField(output.absolutePath, "codec_name") shouldBe "vp9"
          probeField(output.absolutePath, "codec_name", streams = "a") shouldBe "opus"
        }
        output.delete()
      }
      source.delete()
    }

  @Test
  fun `refuses h264 in webm at plan`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val source = noiseClip()
      val composition = compositionOf { clip(MediaSource.of(source.absolutePath)) }

      val verdict =
        fixture.filmstrip.plan(composition, ExportSpec(videoCodec = VideoCodec.H264, container = Container.WebM))
      source.delete()

      verdict
        .shouldBeInstanceOf<Verdict.Incapable>()
        .reasons
        .single()
        .shouldBeInstanceOf<FilmstripError.UnsupportedContainer>()
        .container shouldBe Container.WebM
    }
}
