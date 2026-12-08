package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.test.MovieBoxes.box
import dev.jordond.filmstrip.test.MovieBoxes.movieHeader
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class MovieBoxSpotsTest {
  @Test
  fun theBrandFieldsAndTheVideoBoxesSitWhereTheBuilderWroteThem() =
    runTest {
      listOf(0, 1).forEach { version ->
        val file =
          movieWithBrands(
            movieHeader(1000, 2000) + videoTrackOf(sizedTrackHeader(version, 640, 480), pasp(4, 3)),
            "isom",
            "mp42",
          )

        val spots = spotsOf(file).shouldNotBeNull()

        file.u32At(spots.majorBrand) shouldBe "isom".fourcc()
        file.u32At(spots.minorVersion) shouldBe 512L
        spots.compatibleBrandCount shouldBe 2
        file.u32At(spots.compatibleBrands + 4) shouldBe "mp42".fourcc()
        val size = spots.trackSize.shouldNotBeNull()
        file.u32At(size) shouldBe (640L shl 16)
        file.u32At(size + 4) shouldBe (480L shl 16)
        val aspect = spots.pixelAspect.shouldNotBeNull()
        file.u32At(aspect) shouldBe 4L
        file.u32At(aspect + 4) shouldBe 3L
      }
    }

  @Test
  fun aMovieWithNoVideoTrackGivesNoSizeAndNoAspectSpot() =
    runTest {
      val file =
        movieWithBrands(
          movieHeader(1000, 2000) + videoTrackOf(sizedTrackHeader(0, 0, 0), pasp(4, 3), media = "soun"),
          "isom",
        )

      val spots = spotsOf(file).shouldNotBeNull()

      spots.trackSize.shouldBeNull()
      spots.pixelAspect.shouldBeNull()
    }

  @Test
  fun aTrackHeaderOfAnOddSizeGivesNoSizeSpot() =
    runTest {
      val odd = box("tkhd", ByteArray(60))
      val file = movieWithBrands(movieHeader(1000, 2000) + videoTrackOf(odd, pasp(4, 3)), "isom")

      val spots = spotsOf(file).shouldNotBeNull()

      spots.trackSize.shouldBeNull()
      spots.pixelAspect.shouldNotBeNull()
    }

  @Test
  fun aPaspRunningPastItsEntryGivesNoAspectSpot() =
    runTest {
      val torn = pasp(4, 3).copyOf().also { it[3] = 40 }
      val file = movieWithBrands(movieHeader(1000, 2000) + videoTrackOf(sizedTrackHeader(0, 640, 480), torn), "isom")

      val spots = spotsOf(file).shouldNotBeNull()

      spots.pixelAspect.shouldBeNull()
    }

  @Test
  fun aFileWithNoFileTypeBoxGivesNone() =
    runTest {
      val file = box("moov", movieHeader(1000, 2000) + videoTrackOf(sizedTrackHeader(0, 640, 480)))

      spotsOf(file).shouldBeNull()
    }

  private suspend fun spotsOf(file: ByteArray): MovieBoxSpots? =
    movieBoxSpotsOf(file.size.toLong()) { start, count ->
      file.copyOfRange(start.toInt(), minOf(file.size, start.toInt() + count))
    }

  private fun ByteArray.u32At(at: Long): Long =
    (0 until 4).fold(0L) { all, i ->
      (all shl 8) or
        (this[at.toInt() + i].toLong() and 0xFF)
    }

  private fun String.fourcc(): Long = fold(0L) { all, c -> (all shl 8) or c.code.toLong() }
}
