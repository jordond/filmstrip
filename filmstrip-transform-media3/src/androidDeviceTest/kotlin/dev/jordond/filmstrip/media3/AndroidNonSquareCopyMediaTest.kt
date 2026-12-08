package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.PixelAspect
import dev.jordond.filmstrip.media.displaySizeOf
import dev.jordond.filmstrip.media.movieBoxSpotsOf
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test

class AndroidNonSquareCopyMediaTest : AndroidExportCase() {
  @Test
  fun aSourceWithNonSquarePixelsCopiesWithNoBlocker() =
    runTest(timeout = TIMEOUT) {
      val plan = probe.plan(composition(probe.fixture(ANAMORPHIC)), ExportSpec())

      withClue("the untouched fixture was meant to copy, blocked by ${plan.copyBlockedBy}") {
        plan.path shouldBe ExportPath.Copy
        plan.copyBlockedBy.shouldBeEmpty()
      }
    }

  @Test
  fun theCopyWritesTheSourcesPixelAspectAndTrackSize() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(ANAMORPHIC)
      val sourceVideo = probe.infoOf(source).video.shouldNotBeNull()
      val plan = probe.plan(composition(source), ExportSpec())
      withClue("this export was meant to copy") { plan.path shouldBe ExportPath.Copy }

      val written = probe.export(plan)
      val video = probe.infoOf(MediaSource.ofPath(written.path)).video.shouldNotBeNull()

      withClue("the pixel aspect of ${written.name}") {
        video.pixelAspectRatio shouldBe PixelAspect(4, 3).ratio
        video.pixelAspectRatio shouldBe sourceVideo.pixelAspectRatio
      }
      withClue("the display size of ${written.name}") {
        video.displaySize shouldBe displaySizeOf(video.codedSize, 0, video.pixelAspectRatio)
        video.displaySize shouldBe sourceVideo.displaySize
      }
      withClue("the tkhd width of ${written.name}") { trackWidthOf(written) shouldBe sourceVideo.displaySize.width }
    }

  @Test
  fun aCropTranscodesAndWritesSquarePixelsAtTheDisplaySize() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(ANAMORPHIC)
      val composition =
        Composition(
          listOf(Track(listOf(Clip(source)))),
          listOf(Crop(AspectRatio.Square, fit = Fit.Contain)),
        )
      val plan = probe.plan(composition, ExportSpec())
      withClue("a crop was meant to re-encode") { plan.path shouldBe ExportPath.Transcode }

      val video = probe.infoOf(MediaSource.ofPath(probe.export(plan).path)).video.shouldNotBeNull()

      video.pixelAspectRatio shouldBe 1f
      video.displaySize shouldBe video.codedSize
    }

  private suspend fun trackWidthOf(file: File): Int =
    RandomAccessFile(file, "r").use { handle ->
      val spots =
        movieBoxSpotsOf(handle.length()) { start, count ->
          handle.seek(start)
          ByteArray(count).let { buffer -> buffer.copyOf(maxOf(handle.read(buffer), 0)) }
        }.shouldNotBeNull()
      handle.seek(spots.trackSize.shouldNotBeNull())
      handle.readInt() ushr FIXED_POINT_SHIFT
    }

  private companion object {
    const val ANAMORPHIC = "android_export_anamorphic.mp4"
    const val FIXED_POINT_SHIFT = 16
  }
}
