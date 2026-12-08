package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effects.overlay.StillPixels
import dev.jordond.filmstrip.effects.overlay.StillRaster
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.transform.internal.stillLimitAdjustments
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportFailure
import dev.jordond.filmstrip.webcodecs.internal.OpenedStill
import dev.jordond.filmstrip.webcodecs.internal.StillSamples
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class StillSamplesTest {
  private val pictures = List(PICTURES) { ImageSource.ofBytes(byteArrayOf(it.toByte())) }

  @Test
  fun aSixtyStillEditNeverHoldsMoreThanTheOpenCursorsSamples() =
    runTest {
      val stills = StillSamples(MAX_SIDE, raster = { _, _ -> drawn() })
      var peak = 0
      val open = ArrayDeque<OpenedStill>()
      for (picture in pictures) {
        open += stills.open(picture, picture)
        if (open.size > OPEN_AT_ONCE) {
          open.removeFirst().let {
            it.sample.close()
            it.release()
          }
        }
        peak = maxOf(peak, stills.held)
      }

      peak shouldBeLessThanOrEqual OPEN_AT_ONCE
      stills.decodes shouldBe PICTURES
    }

  @Test
  fun aStillDrawnOverManyFramesIsDecodedOncePerOpen() =
    runTest {
      val stills = StillSamples(MAX_SIDE, capacity = 2, raster = { _, _ -> drawn() })

      repeat(FRAMES) {
        val opened = stills.open(OWNER, pictures.first())
        opened.sample.close()
        opened.release()
      }

      stills.decodes shouldBe 1
      stills.held shouldBe 0
    }

  @Test
  fun aRefusedPictureStopsTheOpenWithItsMessage() =
    runTest {
      val stills = StillSamples(MAX_SIDE, raster = { _, _ -> StillRaster.Refused(REFUSAL) })

      shouldThrow<BrowserExportFailure> { stills.open(OWNER, pictures.first()) }.message shouldBe REFUSAL
    }

  @Test
  fun limitsAreReportedOnceAsApproximatedAdjustments() =
    runTest {
      val clamp = Degradation(DegradationReason.ResolutionClamped, "clamped")
      val stills = StillSamples(MAX_SIDE, raster = { _, _ -> drawn(listOf(clamp)) })

      pictures.take(2).forEach { stills.open(it, it).sample.close() }

      stills.limits.stillLimitAdjustments() shouldHaveSize 1
    }

  @Test
  fun aStillIsKeptPerOwnerSoEqualBytesUnderTwoOwnersDecodeTwice() =
    runTest {
      val stills = StillSamples(MAX_SIDE, capacity = 2, raster = { _, _ -> drawn() })
      val twin = ImageSource.ofBytes(byteArrayOf(0))

      stills.open(OWNER, pictures.first()).release()
      stills.open(Any(), twin).release()
      stills.open(OWNER, pictures.first()).release()

      stills.decodes shouldBe 2
    }

  @Test
  fun theOpenedStillCarriesTheOrientationOfItsDecode() =
    runTest {
      val stills =
        StillSamples(MAX_SIDE, raster = { _, _ -> drawn(orientation = PictureOrientation.ofExif(ROTATED_EXIF)) })

      val opened = stills.open(OWNER, pictures.first())

      opened.orientation shouldBe PictureOrientation.ofExif(ROTATED_EXIF)
    }

  private fun drawn(
    limits: List<Degradation> = emptyList(),
    orientation: PictureOrientation = PictureOrientation.Normal,
  ) = StillRaster.Drawn(
    StillPixels.Codes(ByteArray(SIZE.width * SIZE.height * 4)),
    SIZE,
    orientation = orientation,
    limits = limits,
  )

  private companion object {
    const val PICTURES = 60
    const val OPEN_AT_ONCE = 3
    const val FRAMES = 40
    const val MAX_SIDE = 4096
    const val REFUSAL = "refused"
    const val ROTATED_EXIF = 6
    val OWNER = Any()
    val SIZE = Size(2, 2)
  }
}
