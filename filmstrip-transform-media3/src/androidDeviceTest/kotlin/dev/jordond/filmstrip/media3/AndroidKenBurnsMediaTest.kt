package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.regionAt
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.AndroidKenBurnsMediaTest.Companion.BOUNDARY
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class AndroidKenBurnsMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aPanOverAPhotoShowsTheRegionTheSharedInterpolationNames() =
    runTest(timeout = TIMEOUT) {
      val edit = composition(Clip(stillSource(), effects = listOf(PAN)))
      val span = TimeRange.of(Duration.ZERO, PHOTO)

      val written = export(edit)

      FRACTIONS.forEach { fraction ->
        val at = PHOTO * fraction
        assertRedFraction(eightBitFrameAt(written, at), PAN.regionAt(at, span), "at $fraction through the photo")
      }
    }

  @Test
  fun aPanIsMeasuredFromWhereTheClipSitsOnTheCompositionTimeline() =
    runTest(timeout = TIMEOUT) {
      val opening = probe.fixture(CLIP)
      val edit = composition(Clip(opening), Clip(stillSource(), effects = listOf(PAN)))
      val span = TimeRange.of(CLIP_LENGTH, CLIP_LENGTH + PHOTO)

      val written = export(edit)

      FRACTIONS.forEach { fraction ->
        val at = CLIP_LENGTH + PHOTO * fraction
        assertRedFraction(eightBitFrameAt(written, at), PAN.regionAt(at, span), "at $fraction through the photo")
      }
    }

  @Test
  fun aCurvedPanShowsTheRegionItsCurveNames() =
    runTest(timeout = TIMEOUT) {
      val span = TimeRange.of(Duration.ZERO, PHOTO)
      val at = PHOTO * MIDPOINT

      CURVES.forEach { easing ->
        val pan = KenBurns(PAN.from, PAN.to, easing)
        val written = export(composition(Clip(stillSource(), effects = listOf(pan))))

        assertRedFraction(eightBitFrameAt(written, at), pan.regionAt(at, span), "halfway through a $easing pan")
      }
    }

  @Test
  fun aPanOverAVideoClipMovesTheFrameAsItRuns() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP)
      val panned = export(composition(Clip(source, effects = listOf(PAN))))
      val plain = export(composition(Clip(source)))

      val early = eightBitFrameAt(panned, CLIP_LENGTH * FRACTIONS.first())
      val late = eightBitFrameAt(panned, CLIP_LENGTH * FRACTIONS.last())
      val untouched = eightBitFrameAt(plain, CLIP_LENGTH * FRACTIONS.first())

      withClue("the panned video showed the same color at both readings, so nothing travelled") {
        (distance(early.averageAt(CENTRE, CENTRE), late.averageAt(CENTRE, CENTRE)) > MOVED) shouldBe true
      }
      withClue("the panned video matched the untouched one, so the pan resolved to nothing") {
        (distance(early.averageAt(CENTRE, CENTRE), untouched.averageAt(CENTRE, CENTRE)) > MOVED) shouldBe true
      }
    }

  private fun assertRedFraction(
    frame: Bitmap,
    region: NormalizedRect,
    where: String,
  ) {
    val expected = ((BOUNDARY - region.left) / region.width).coerceIn(0f, 1f)
    val measured = frame.redSpan()

    withClue("$where the region $region should leave $expected red, measured $measured") {
      (abs(measured - expected) < TOLERANCE) shouldBe true
    }
  }

  private fun Bitmap.redSpan(): Float {
    var red = 0
    for (column in 0 until SAMPLES) {
      val (r, _, b) = averageAt((column + 0.5f) / SAMPLES, CENTRE)
      if (r > b) red++
    }
    return red.toFloat() / SAMPLES
  }

  private suspend fun export(composition: Composition): File = probe.export(composition, ExportSpec())

  private fun composition(vararg clips: Clip) = Composition(listOf(Track(clips.toList())))

  private fun stillSource() = MediaSource.Image(ImageSource.ofPath(splitPhotoFile().path), PHOTO)

  private fun splitPhotoFile(): File {
    val file = File(probe.context.cacheDir, "ken-burns-split.png")
    if (file.exists()) return file

    val bitmap = Bitmap.createBitmap(PHOTO_WIDTH, PHOTO_HEIGHT, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint()
    val edge = PHOTO_WIDTH * BOUNDARY
    paint.color = Color.RED
    canvas.drawRect(0f, 0f, edge, PHOTO_HEIGHT.toFloat(), paint)
    paint.color = Color.BLUE
    canvas.drawRect(edge, 0f, PHOTO_WIDTH.toFloat(), PHOTO_HEIGHT.toFloat(), paint)
    file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    return file
  }

  private companion object {
    val CLIP_LENGTH = 2.seconds

    val PHOTO = 4.seconds

    val FRACTIONS = listOf(0.4, 0.6)

    const val MIDPOINT = 0.5

    val CURVES = listOf(Easing.EaseIn, Easing.EaseOut)

    const val BOUNDARY = 0.5f

    val PAN =
      KenBurns(
        from = NormalizedRect(0f, 0f, 0.4f, 1f),
        to = NormalizedRect(0.6f, 0f, 1f, 1f),
        easing = Easing.Linear,
      )

    const val PHOTO_WIDTH = 640
    const val PHOTO_HEIGHT = 360

    const val CENTRE = 0.5f
    const val SAMPLES = 40

    const val TOLERANCE = 0.1f

    const val MOVED = 60
  }
}
