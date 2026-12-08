package dev.jordond.filmstrip.media3

import android.media.MediaExtractor
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.movieBoxSpotsOf
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test

class AndroidMovExportMediaTest : AndroidExportCase() {
  @Test
  fun aTranscodeAskedForMovWritesTheQuickTimeBrandAndStaysDecodable() =
    runTest(timeout = TIMEOUT) {
      val plan = probe.plan(composition(probe.fixture(CLIP_B)), ExportSpec(container = Container.Mov, heightPx = 240))
      withClue("the export was meant to re-encode") { plan.path shouldBe ExportPath.Transcode }
      withClue("the plan writes ${plan.output.container}") { plan.output.container shouldBe Container.Mov }

      val written = exportToFile(plan)

      withClue("the major brand of ${written.name}") { brandsOf(written) shouldBe QUICKTIME }
      tracksOf(written).let { tracks ->
        withClue("the tracks the extractor found: $tracks") {
          tracks.sorted() shouldBe
            listOf("audio", "video")
        }
      }
    }

  @Test
  fun aCopyAskedForMovWritesTheQuickTimeBrandAndKeepsTheStreams() =
    runTest(timeout = TIMEOUT) {
      val plan = probe.plan(composition(probe.fixture(CLIP)), ExportSpec(container = Container.Mov))
      withClue("this export was meant to copy the streams across") { plan.path shouldBe ExportPath.Copy }
      withClue("the plan writes ${plan.output.container}") { plan.output.container shouldBe Container.Mov }

      val written = exportToFile(plan)

      withClue("the major brand of ${written.name}") { brandsOf(written) shouldBe QUICKTIME }
      tracksOf(written).let { tracks ->
        withClue("the tracks the extractor found: $tracks") {
          tracks.sorted() shouldBe
            listOf("audio", "video")
        }
      }
    }

  @Test
  fun anMp4ExportKeepsItsDurationAndTracksWhenReProbed() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP)
      val plan = probe.plan(composition(source), ExportSpec(container = Container.Mp4))

      val written = export(plan)

      withClue("the source plays ${probe.infoOf(source).duration}, the export ${written.duration}") {
        written.duration shouldBeCloseTo probe.infoOf(source).duration
      }
      withClue("the export has no audio track") { written.audio.shouldNotBeNull() }
    }

  private suspend fun exportToFile(plan: dev.jordond.filmstrip.export.ExportPlan): File {
    val statuses = withContext(Dispatchers.Default) { probe.filmstrip.export(plan, MediaSink.temporary()).toList() }
    val success = statuses.last().also { if (it is ExportStatus.Failure) throw AssertionError(it.error.message) }
    val output: MediaInfo = success.shouldBeInstanceOf<ExportStatus.Success>().info
    withClue("the export has no video track in $output") { output.video.shouldNotBeNull() }
    val source = success.output.asSource().shouldBeInstanceOf<MediaSource.Path>()
    return File(source.path)
  }

  private suspend fun brandsOf(file: File): String =
    RandomAccessFile(file, "r").use { handle ->
      val spots =
        movieBoxSpotsOf(handle.length()) { start, count ->
          handle.seek(start)
          ByteArray(count).let { buffer -> buffer.copyOf(maxOf(handle.read(buffer), 0)) }
        }.shouldNotBeNull()
      handle.seek(spots.majorBrand)
      ByteArray(BRAND_BYTES).also { handle.readFully(it) }.decodeToString()
    }

  private fun tracksOf(file: File): List<String> {
    val extractor = MediaExtractor()
    return try {
      extractor.setDataSource(file.path)
      List(extractor.trackCount) {
        extractor
          .getTrackFormat(it)
          .getString("mime")
          .orEmpty()
          .substringBefore('/')
      }
    } finally {
      extractor.release()
    }
  }

  private companion object {
    const val QUICKTIME = "qt  "
    const val BRAND_BYTES = 4
    const val CLIP_B = "android_export_b.mp4"
  }
}
