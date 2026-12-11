package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.util.Base64
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.blurPlane
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.still.decodeStill
import dev.jordond.filmstrip.test.AlphaStills
import dev.jordond.filmstrip.test.HevcAlphaClips
import dev.jordond.filmstrip.test.WebmAlphaClips
import dev.jordond.filmstrip.test.writeAtomically
import dev.jordond.filmstrip.transform.internal.geometry.blendOverFill
import dev.jordond.filmstrip.transform.internal.geometry.blurPlan
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeGreaterThan
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.io.encoding.Base64 as KotlinBase64

@OptIn(ExperimentalEncodingApi::class)
class AndroidSourceAlphaMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aHalfTransparentPictureOverASolidFillReadsTheSharedBlend() =
    runTest(timeout = TIMEOUT) {
      val fill = Fill.Solid(SLATE)
      val opaque = probe.written(composition(picture(OPAQUE_ALPHA), fill)).rgbAt(LEFT_AT, MID_ROW)
      val clear = probe.written(composition(picture(0), fill)).rgbAt(LEFT_AT, MID_ROW)
      val half = probe.written(composition(picture(HALF_ALPHA), fill)).rgbAt(LEFT_AT, MID_ROW)

      assertBlend(half, opaque, clear)
    }

  @Test
  fun aHeicFromHeifEncQ95OfAHalfAlphaPngOverASolidFillDrawsTheAlphaItsDecoderKeeps() =
    runTest(timeout = TIMEOUT) {
      assumeTrue(Build.VERSION.SDK_INT >= HEIC_MIN_API)

      assertKeptHalfStill(AlphaStills.HEIC_HALF, "heic")
    }

  @Test
  fun anAvifFromAvifEncQ100Yuv444Bt709OfAHalfAlphaPngOverASolidFillDrawsTheAlphaItsDecoderKeeps() =
    runTest(timeout = TIMEOUT) {
      assumeTrue(Build.VERSION.SDK_INT >= AVIF_MIN_API)

      assertKeptHalfStill(AlphaStills.AVIF_HALF, "avif")
    }

  private suspend fun assertKeptHalfStill(
    encoded: String,
    extension: String,
  ) {
    val file = stillOf(encoded, extension)
    val decoded = decodeStill(file.readBytes())
    val keptAlpha = Color.alpha(decoded.getPixel(decoded.width / 4, decoded.height / 2))
    val still = MediaSource.Image(ImageSource.ofPath(file.path), LENGTH)
    val written = probe.written(composition(still, Fill.Solid(SLATE)))

    val clear = probe.written(composition(picture(0), Fill.Solid(SLATE))).rgbAt(LEFT_AT, MID_ROW)
    val left = written.rgbAt(LEFT_AT, MID_ROW)
    val right = written.rgbAt(RIGHT_AT, MID_ROW)
    val expected =
      Triple(
        blendOverFill(right.first, keptAlpha, clear.first),
        blendOverFill(right.second, keptAlpha, clear.second),
        blendOverFill(right.third, keptAlpha, clear.third),
      )
    assertWithin(left, expected, "left half of a $extension whose decoder kept alpha $keptAlpha, over the fill")
  }

  private fun stillOf(
    encoded: String,
    extension: String,
  ): File =
    File(probe.context.cacheDir, "source-alpha-half.$extension").also { file ->
      file.writeAtomically { it.write(Base64.decode(encoded, Base64.DEFAULT)) }
    }

  @Test
  fun aHalfTransparentPictureOverABlurredFillReadsTheSharedBlendOfItsOwnCover() =
    runTest(timeout = TIMEOUT) {
      val fill = Fill.Blurred(radius = RADIUS, dim = 0f)
      val frame = probe.plan(composition(picture(OPAQUE_ALPHA), fill)).output.size
      val opaque = probe.written(composition(picture(OPAQUE_ALPHA), fill))
      val half = probe.written(composition(picture(HALF_ALPHA), fill))

      val left = opaque.rgbAt(LEFT_AT, MID_ROW)
      val right = opaque.rgbAt(RIGHT_AT, MID_ROW)
      val sigma = fill.blurPlan(frame).let { it.sigmaPx / it.width }
      for (at in listOf(LEFT_AT, NEAR_STEP_AT)) {
        val cover =
          listOf(left.first to right.first, left.second to right.second, left.third to right.third).map { (l, r) ->
            val plane =
              DoubleArray(frame.width * frame.height) {
                if (it % frame.width < frame.width / 2) l.toDouble() else r.toDouble()
              }
            val blurred = blurPlane(plane, DoubleArray(plane.size) { 1.0 }, frame.width, frame.height, sigma)
            blurred[(MID_ROW * frame.height).toInt() * frame.width + (at * frame.width).toInt()].roundToInt()
          }
        val source = opaque.rgbAt(at, MID_ROW)
        withClue("the cover has to differ from the source or this cannot tell a blend from no blend") {
          abs(cover[0] - source.first) shouldBeGreaterThan MIN_COVER_GAP
        }
        assertBlend(half.rgbAt(at, MID_ROW), source, Triple(cover[0], cover[1], cover[2]))
      }
    }

  @Test
  fun aPictureWithAClearHalfIsCoveredByABlurWeightedByItsAlpha() =
    runTest(timeout = TIMEOUT) {
      val fill = Fill.Blurred(radius = CLEAR_RADIUS, dim = 0f)
      val frame = probe.plan(composition(picture(OPAQUE_ALPHA), fill)).output.size
      val source = probe.written(composition(picture(OPAQUE_ALPHA), fill)).rgbAt(LEFT_AT, MID_ROW)
      val drawn = probe.written(composition(clearHalfPicture(), fill))
      val sigma = fill.blurPlan(frame).let { it.sigmaPx / it.width }
      val alpha = DoubleArray(frame.width * frame.height) { if (it % frame.width < frame.width / 2) 1.0 else 0.0 }

      for (at in listOf(CLEAR_AT, NEAR_EDGE_AT)) {
        val cover =
          listOf(source.first, source.second, source.third).map { level ->
            val plane = DoubleArray(alpha.size) { if (alpha[it] > 0.0) level.toDouble() else 0.0 }
            blurPlane(plane, alpha, frame.width, frame.height, sigma)[
              (MID_ROW * frame.height).toInt() * frame.width + (at * frame.width).toInt(),
            ].roundToInt()
          }
        assertWithin(drawn.rgbAt(at, MID_ROW), Triple(cover[0], cover[1], cover[2]), "at $at")
      }
    }

  @Test
  fun aVp9WebmOverASolidFillReadsItsRampAlphaAtEveryStop() =
    runTest(timeout = TIMEOUT) {
      val clip = Clip(ramp("ramp-vp9.webm", WebmAlphaClips.RAMP_VP9))

      assertRamp(
        listOf(clip),
        listOf(Stop(200.milliseconds, 2), Stop(700.milliseconds, 7), Stop(2200.milliseconds, 22)),
      )
    }

  @Test
  fun aVp8WebmOverASolidFillReadsItsRampAlpha() =
    runTest(timeout = TIMEOUT) {
      val clip = Clip(ramp("ramp-vp8.webm", WebmAlphaClips.RAMP_VP8))

      assertRamp(listOf(clip), listOf(Stop(500.milliseconds, 5), Stop(1700.milliseconds, 17)))
    }

  @Test
  fun aVp9WebmSecondInASequenceReadsItsOwnRampNotTheCompositionClock() =
    runTest(timeout = TIMEOUT) {
      val source = ramp("ramp-vp9.webm", WebmAlphaClips.RAMP_VP9)
      val length = RAMP_LENGTH

      assertRamp(
        listOf(Clip(source), Clip(source)),
        listOf(Stop(length + 300.milliseconds, 3), Stop(length + 1400.milliseconds, 14)),
      )
    }

  @Test
  fun aVp9WebmTrimmedOffAKeyFrameReadsTheRampFromTheTrim() =
    runTest(timeout = TIMEOUT) {
      val source = ramp("ramp-vp9.webm", WebmAlphaClips.RAMP_VP9)
      val clip = Clip(source, TimeRange.of(330.milliseconds, RAMP_LENGTH))

      assertRamp(listOf(clip), listOf(Stop(400.milliseconds, 7), Stop(1200.milliseconds, 15)))
    }

  @Test
  fun aVp9WebmAtDoubleSpeedReadsTheRampAtTwiceThePace() =
    runTest(timeout = TIMEOUT) {
      val clip = Clip(ramp("ramp-vp9.webm", WebmAlphaClips.RAMP_VP9), speed = ClipSpeed.Constant(2.0))

      assertRamp(listOf(clip), listOf(Stop(300.milliseconds, 6), Stop(1000.milliseconds, 20)))
    }

  @Test
  fun aVp9WebmOnALoopPassReadsItsRampFromTheStartOfThePass() =
    runTest(timeout = TIMEOUT) {
      val clip = Clip(ramp("ramp-vp9.webm", WebmAlphaClips.RAMP_VP9))

      assertRamp(
        listOf(clip),
        listOf(Stop(RAMP_LENGTH + 700.milliseconds, 7), Stop(RAMP_LENGTH + 1400.milliseconds, 14)),
        looping = true,
      )
    }

  @Test
  fun aVp9WebmOverABlurredFillPutsItsFrameAlphaIntoTheCover() =
    runTest(timeout = TIMEOUT) {
      assertCoverFollowsAlpha(ramp("ramp-vp9.webm", WebmAlphaClips.RAMP_VP9))
    }

  private suspend fun assertCoverFollowsAlpha(source: MediaSource) {
    val clips = listOf(Clip(source))
    val exported = probe.export(Composition(listOf(Track(clips)), fill = Fill.Blurred(radius = RADIUS, dim = 0f)))

    val early = probe.frame(exported, 200.milliseconds)
    val late = probe.frame(exported, 2200.milliseconds)
    val row = (early.height * NEAR_BOUNDARY_ROW).toInt()

    withClue("the cover has to follow the alpha of the frame under it") {
      Color.red(
        late.getPixel(late.width / 2, row),
      ) - Color.red(early.getPixel(early.width / 2, row)) shouldBeGreaterThan
        MIN_COVER_GAP * 2
    }
  }

  @Test
  fun aLayeredHevcClipOverASolidFillReadsItsRampAlphaAtEveryStop() =
    runTest(timeout = TIMEOUT) {
      assertRamp(
        listOf(Clip(hevcRamp())),
        listOf(
          Stop(Duration.ZERO, 0),
          Stop(200.milliseconds, 2),
          Stop(700.milliseconds, 7),
          Stop(2200.milliseconds, 22),
          Stop(2900.milliseconds, 29),
        ),
      )
    }

  @Test
  fun aLayeredHevcClipSecondInASequenceReadsItsOwnRamp() =
    runTest(timeout = TIMEOUT) {
      val source = hevcRamp()

      assertRamp(
        listOf(Clip(source), Clip(source)),
        listOf(Stop(RAMP_LENGTH + 300.milliseconds, 3), Stop(RAMP_LENGTH + 1400.milliseconds, 14)),
      )
    }

  @Test
  fun aLayeredHevcClipTrimmedOffAKeyFrameReadsTheRampFromTheTrim() =
    runTest(timeout = TIMEOUT) {
      val clip = Clip(hevcRamp(), TimeRange.of(530.milliseconds, RAMP_LENGTH))

      assertRamp(listOf(clip), listOf(Stop(200.milliseconds, 7), Stop(1000.milliseconds, 15)))
    }

  @Test
  fun aLayeredHevcClipAtDoubleSpeedReadsTheRampAtTwiceThePace() =
    runTest(timeout = TIMEOUT) {
      val clip = Clip(hevcRamp(), speed = ClipSpeed.Constant(2.0))

      assertRamp(listOf(clip), listOf(Stop(300.milliseconds, 6), Stop(1000.milliseconds, 20)))
    }

  @Test
  fun aLayeredHevcClipOnALoopPassReadsItsRampFromTheStartOfThePass() =
    runTest(timeout = TIMEOUT) {
      assertRamp(
        listOf(Clip(hevcRamp())),
        listOf(Stop(RAMP_LENGTH + 700.milliseconds, 7), Stop(RAMP_LENGTH + 1400.milliseconds, 14)),
        looping = true,
      )
    }

  @Test
  fun aLayeredHevcClipOverABlurredFillPutsItsFrameAlphaIntoTheCover() =
    runTest(timeout = TIMEOUT) {
      assertCoverFollowsAlpha(hevcRamp())
    }

  private fun hevcRamp(): MediaSource = ramp("ramp-hevc.mov", HevcAlphaClips.RAMP)

  private class Stop(
    val at: Duration,
    val sourceFrame: Int,
  )

  private suspend fun assertRamp(
    clips: List<Clip>,
    stops: List<Stop>,
    looping: Boolean = false,
  ) {
    val tracks =
      if (looping) {
        val underlay = MediaSource.ofPath(probe.fixtureFile(UNDERLAY).path)
        listOf(
          Track(clips, looping = true),
          Track(listOf(Clip(underlay, trim = TimeRange.of(Duration.ZERO, UNDERLAY_RUN))), content = TrackContent.Audio),
        )
      } else {
        listOf(Track(clips))
      }
    val overBlack = probe.export(Composition(tracks, fill = Fill.Solid(BLACK)))
    val overWhite = probe.export(Composition(tracks, fill = Fill.Solid(WHITE)))
    for (stop in stops) {
      val black = probe.frame(overBlack, stop.at)
      val white = probe.frame(overWhite, stop.at)
      for ((row, alpha) in listOf(
        TOP_ROW to WebmAlphaClips.alphaAt(stop.sourceFrame),
        BOTTOM_ROW to WebmAlphaClips.bottomAlphaAt(stop.sourceFrame),
      )) {
        val at = Pair(black.width / 2, (black.height * row).toInt())
        val whitePixel = white.getPixel(at.first, at.second)
        val blackPixel = black.getPixel(at.first, at.second)
        val read =
          listOf(
            Color.red(whitePixel) - Color.red(blackPixel),
            Color.green(whitePixel) - Color.green(blackPixel),
            Color.blue(whitePixel) - Color.blue(blackPixel),
          ).average()
        val expected = blendOverFill(0, alpha, WHITE_CODE) - blendOverFill(0, alpha, 0)
        withClue("at ${stop.at}, source frame ${stop.sourceFrame}, row $row, read $read, expected $expected") {
          abs(read - expected) shouldBeLessThanOrEqual RAMP_ALPHA_CODES
        }
        val colour = if (row == TOP_ROW) TOP_COLOUR else BOTTOM_COLOUR
        assertWithin(
          Triple(Color.red(blackPixel), Color.green(blackPixel), Color.blue(blackPixel)),
          Triple(
            blendOverFill(colour.first, alpha, 0),
            blendOverFill(colour.second, alpha, 0),
            blendOverFill(colour.third, alpha, 0),
          ),
          "over black at ${stop.at}, row $row",
        )
      }
    }
  }

  private fun ramp(
    name: String,
    encoded: String,
  ): MediaSource {
    val file = File(probe.context.cacheDir, name)
    file.writeAtomically { it.write(KotlinBase64.decode(encoded)) }
    return MediaSource.ofPath(file.path)
  }

  private fun assertWithin(
    read: Triple<Int, Int, Int>,
    expected: Triple<Int, Int, Int>,
    context: String,
  ) {
    val off =
      maxOf(
        abs(read.first - expected.first),
        abs(read.second - expected.second),
        abs(read.third - expected.third),
      )
    withClue("$context, read $read, expected $expected, off by $off") {
      off.toDouble() shouldBeLessThanOrEqual
        WRITTEN_COLOUR_CODES
    }
  }

  private fun assertBlend(
    read: Triple<Int, Int, Int>,
    source: Triple<Int, Int, Int>,
    fill: Triple<Int, Int, Int>,
  ) {
    val expected =
      Triple(
        blendOverFill(source.first, HALF_ALPHA, fill.first),
        blendOverFill(source.second, HALF_ALPHA, fill.second),
        blendOverFill(source.third, HALF_ALPHA, fill.third),
      )
    assertWithin(read, expected, "source $source, fill $fill")
  }

  private fun composition(
    source: MediaSource,
    fill: Fill,
  ): Composition = Composition(listOf(Track(listOf(Clip(source)))), fill = fill)

  private fun picture(alpha: Int): MediaSource {
    val file = File(probe.context.cacheDir, "source-alpha-$alpha.png")
    if (!file.exists()) {
      val pixels =
        IntArray(SOURCE.width * SOURCE.height) {
          val rgb = if (it % SOURCE.width < SOURCE.width / 2) WARM else COOL
          (alpha shl ALPHA_SHIFT) or rgb
        }
      val bitmap = Bitmap.createBitmap(pixels, SOURCE.width, SOURCE.height, Bitmap.Config.ARGB_8888)
      file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    }
    return MediaSource.Image(ImageSource.ofPath(file.path), LENGTH)
  }

  private fun clearHalfPicture(): MediaSource {
    val file = File(probe.context.cacheDir, "source-alpha-clear-half.png")
    if (!file.exists()) {
      val pixels =
        IntArray(SOURCE.width * SOURCE.height) {
          if (it % SOURCE.width < SOURCE.width / 2) (OPAQUE_ALPHA shl ALPHA_SHIFT) or WARM else 0
        }
      val bitmap = Bitmap.createBitmap(pixels, SOURCE.width, SOURCE.height, Bitmap.Config.ARGB_8888)
      file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    }
    return MediaSource.Image(ImageSource.ofPath(file.path), LENGTH)
  }

  private companion object {
    val SOURCE = Size(640, 360)
    val LENGTH = 500.milliseconds

    const val WARM = 0xE61E1E
    const val COOL = 0x1E1EE6
    val SLATE = ArgbColor(0xFF2F4F6F)
    const val HEIC_MIN_API = 28
    const val AVIF_MIN_API = 34
    const val OPAQUE_ALPHA = 255
    const val HALF_ALPHA = 128
    const val ALPHA_SHIFT = 24
    const val PNG_QUALITY = 100

    const val RADIUS = 0.5f
    const val LEFT_AT = 0.25f
    const val RIGHT_AT = 0.75f
    const val NEAR_STEP_AT = 0.4f
    const val CLEAR_AT = 0.75f
    const val NEAR_EDGE_AT = 0.6f
    const val CLEAR_RADIUS = 0.25f
    const val MID_ROW = 0.5f
    const val NEAR_BOUNDARY_ROW = 0.45
    const val MIN_COVER_GAP = 12
    val RAMP_LENGTH = 3.seconds
    val UNDERLAY_RUN = 5_300.milliseconds
    const val UNDERLAY = "android_export_long.mp4"
    val BLACK = ArgbColor(0xFF000000)
    val WHITE = ArgbColor(0xFFFFFFFF)
    const val WHITE_CODE = 255
    const val TOP_ROW = 0.25
    const val BOTTOM_ROW = 0.75
    const val RAMP_ALPHA_CODES = 4.0
    val TOP_COLOUR = Triple(199, 39, 39)
    val BOTTOM_COLOUR = Triple(40, 39, 199)
  }
}
