package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Invert
import dev.jordond.filmstrip.effects.color.Saturation
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP_B
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HLG_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.FRAME_PROCESSOR_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.deviceGlIsSurfaceless
import dev.jordond.filmstrip.test.FrameCodes
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.test.assumeDecodesTenBitHevc
import dev.jordond.filmstrip.test.assumeEncodesHdr
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.test.eightBitFrameCodesAt
import dev.jordond.filmstrip.test.tenBitFrameCodesAt
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.test.runTest
import org.junit.AssumptionViolatedException
import java.io.File
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidRouteIdentityMediaTest {
  private val readback = RouteReadback(KEEP_EVERY, KEEP_AT_MOST)
  private val probe = Media3ExportProbe { addEffectResolver(readback.resolver) }
  private val routeProbes =
    Media3Route.entries.associateWith { route ->
      Media3ExportProbe(Media3RoutePicker.Fixed(route)) { addEffectResolver(readback.resolver) }
    }

  @BeforeTest
  fun needsTheRoute() {
    if (Build.VERSION.SDK_INT < FRAME_PROCESSOR_MIN_SDK) {
      throw AssumptionViolatedException("the frame processor route runs from API $FRAME_PROCESSOR_MIN_SDK")
    }
  }

  @Test
  fun aVideoClipDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) { assertSameOnBothRoutes("video", edit(Clip(probe.fixture(CLIP)))) }

  @Test
  fun aStillDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      val still = MediaSource.Image(ImageSource.ofPath(detailedPicture().path), 1.seconds)

      assertSameOnBothRoutes("still", edit(Clip(still)))
    }

  @Test
  fun aTwentyFourFrameClipOnThirtyDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) { assertSameOnBothRoutes("24 on 30", edit(Clip(probe.fixture(CLIP_24FPS)))) }

  @Test
  fun aHeldSlotDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      val slow =
        retimeSamples(probe.fixtureFile(CLIP), File(probe.context.cacheDir, "route_one_a_second.mp4"), 1.seconds)
      val clip =
        Clip(MediaSource.ofPath(slow.path), TimeRange.of(Duration.ZERO, 2.seconds), speed = ClipSpeed.Constant(0.25))

      assertSameOnBothRoutes("held slot", edit(clip))
    }

  @Test
  fun aRampDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      val ramp =
        ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(1.seconds, 0.4), SpeedPoint(2.seconds, 1.0)))

      assertSameOnBothRoutes("ramp", edit(Clip(probe.fixture(CLIP), speed = ramp)))
    }

  @Test
  fun anOverlayDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      assertSameOnBothRoutes("overlay", edit(Clip(probe.fixture(CLIP)), listOf(probe.watermark(Corner.TopEnd))))
    }

  @Test
  fun aColourMatrixDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      val clip = Clip(probe.fixture(CLIP), effects = listOf(Saturation(HALF_SATURATION)))

      assertSameOnBothRoutes("colour matrix", edit(clip))
    }

  @Test
  fun aBlurredFillDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      val clip = Clip(probe.fixture(CLIP), effects = listOf(Scale(heightPx = SMALL_HEIGHT)))

      assertSameOnBothRoutes("fill", edit(clip, fill = Fill.Blurred(radius = BLUR_RADIUS, dim = 0f)))
    }

  @Test
  fun aCaptionDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      val caption = TextOverlay(text = "ROUTE", anchor = Anchor.Center)

      assertSameOnBothRoutes("caption", edit(Clip(probe.fixture(CLIP)), listOf(caption)))
    }

  @Test
  fun aFadeThroughDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) { assertSameOnBothRoutes("fade through", fadeThrough()) }

  @Test
  fun aFadeThroughUnderAGradeAndAnOverlayOnAFillDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) { assertSameOnBothRoutes("mix position", mixPosition()) }

  @Test
  fun theGradeStaysUnderTheFadeAndTheOverlayOverItOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      listOf(Media3Route.Single, Media3Route.TwoInput).forEach { route ->
        val (file, _) = exportOn(route, mixPosition(), SPEC)
        val last = eightBitFrameAt(file, videoSampleTimes(file).last())
        val width = last.width
        val height = last.height

        withClue("$route: the last frame is the authored colour, ungraded, where the overlay is not") {
          offColour(last, 0 until width, height * 3 / 4 until height).shouldBeEmpty()
          offColour(last, 0 until width / 2, 0 until height).shouldBeEmpty()
        }
        withClue("$route: the overlay draws over the colour in its corner") {
          offColour(last, width / 2 until width, 0 until height / 2).shouldNotBeEmpty()
        }
      }
    }

  @Test
  fun aWipeAgainstAColourDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) { assertSameOnBothRoutes("wipe", wipeAgainstColour()) }

  @Test
  fun aKeptHlgWipeAgainstAColourDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      assumeKeptHlg()

      assertSameOnBothRoutes("HLG wipe", wipeAgainstColour(HLG_CLIP), KEPT_SPEC, TEN_BITS)
    }

  @Test
  fun aKeptHlgFadeThroughDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      assumeKeptHlg()

      assertSameOnBothRoutes("HLG fade", fadeThrough(HLG_CLIP, HLG_CLIP), KEPT_SPEC, TEN_BITS)
    }

  @Test
  fun aToneMappedHlgWipeAgainstAColourDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      assumeDecodesTenBitHevc()

      assertSameOnBothRoutes("tone mapped wipe", wipeAgainstColour(HLG_CLIP), TONE_MAPPED_SPEC)
    }

  @Test
  fun anSdClipTaggedBt601DrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      val file = File(probe.context.cacheDir, "route_sd_601.mp4")
      if (!file.exists()) probe.writeBarsClip(file, SD_WIDTH, SD_HEIGHT, SD_BARS, MediaFormat.COLOR_STANDARD_BT601_NTSC)

      assertSameOnBothRoutes("BT.601", edit(Clip(MediaSource.ofPath(file.path))))
    }

  @Test
  fun aKeptHlgClipDrawsTheSameOnBothRoutes() =
    runTest(timeout = TIMEOUT) {
      assumeKeptHlg()

      assertSameOnBothRoutes("HLG kept", edit(Clip(probe.fixture(HLG_CLIP))), KEPT_SPEC, TEN_BITS)
    }

  @Test
  fun aToneMappedPqClipDrawsTheSameOnBothRoutesUnderTheSameTag() =
    runTest(timeout = TIMEOUT) { assertToneMapped(HDR_CLIP) }

  @Test
  fun aToneMappedHlgClipDrawsTheSameOnBothRoutesUnderTheSameTag() =
    runTest(timeout = TIMEOUT) { assertToneMapped(HLG_CLIP) }

  private suspend fun assumeKeptHlg() {
    assumeDecodesTenBitHevc()
    probe.filmstrip.assumeEncodesHdr()
    Media3RoutePicker
      .Fixed(Media3Route.TwoInput)
      .refusal(Build.VERSION.SDK_INT, RouteGrade.KeptHlg, null, drawsTwoPictures = false, ::deviceGlIsSurfaceless)
      ?.let { limit -> throw AssumptionViolatedException(limit) }
  }

  private suspend fun assertToneMapped(clip: String) {
    assumeDecodesTenBitHevc()
    assertSameOnBothRoutes("tone mapped $clip", edit(Clip(probe.fixture(clip))), TONE_MAPPED_SPEC)
  }

  private suspend fun assertSameOnBothRoutes(
    name: String,
    edit: Composition,
    spec: ExportSpec = SPEC,
    bits: Int = EIGHT_BITS,
  ) {
    val (todayFile, today) = exportOn(Media3Route.Single, edit, spec)
    val (routeFile, route) = exportOn(Media3Route.TwoInput, edit, spec)

    withClue("$name: today's export ran on ${today.glThread}") { today.glThread shouldNotContain ROUTE_GL_THREAD }
    withClue("$name: the route's export ran on ${route.glThread}") { route.glThread shouldContain ROUTE_GL_THREAD }
    withClue("$name: frames before the encoder") { route.times shouldBe today.times }
    withClue("$name: written samples") { videoSampleTimes(routeFile) shouldBe videoSampleTimes(todayFile) }
    withClue("$name: pictures read before the encoder") { route.pictures.keys shouldBe today.pictures.keys }

    val tolerance = if (bits == TEN_BITS) MEDIA3_ROUTE_HLG_TEN_BIT_CODES else MEDIA3_ROUTE_SDR_CODES
    today.pictures.forEach { (time, expected) ->
      val difference = route.pictures.getValue(time).differences(expected)
      Log.i(TAG, "$name before the encoder at $time: worst ${difference.worst} share ${difference.share}")
      withClue("$name: the route reads ${difference.worst} codes from today at $time us") {
        difference.worst shouldBeLessThanOrEqual tolerance
      }
    }

    val tags = colourTagOf(todayFile) to colourTagOf(routeFile)
    Log.i(TAG, "$name colour tags today ${tags.first} route ${tags.second}")
    withClue("$name: the route's encoder must carry today's colour tag") { tags.second shouldBe tags.first }

    val picture = today.pictures.values.first()
    val mean = encodedMean(todayFile, routeFile, today.pictures.keys.sorted(), bits, picture)
    Log.i(TAG, "$name through the encoder: mean $mean")
    withClue("$name: the route's encoded frames sit a mean of $mean codes from today's") {
      mean shouldBeLessThanOrEqual DEVICE_ENCODER_ROUTE_MEAN_CODES
    }
  }

  private suspend fun exportOn(
    route: Media3Route,
    edit: Composition,
    spec: ExportSpec,
  ): Pair<File, RouteRead> {
    readback.clear()
    val file = routeProbes.getValue(route).export(edit, spec)
    return file to readback.read()
  }

  private fun encodedMean(
    today: File,
    route: File,
    times: List<Long>,
    bits: Int,
    picture: ReadPicture,
  ): Double {
    var apart = 0L
    var samples = 0L
    times.forEach { time ->
      val at = time.microseconds
      val expected = frameAt(today, at, bits)
      val got = frameAt(route, at, bits)
      withClue("the encoder must keep the ${picture.width}x${picture.height} frame it was given") {
        expected.size.width shouldBe picture.width
        expected.size.height shouldBe picture.height
        got.size shouldBe expected.size
      }
      val width = expected.size.width
      val height = expected.size.height
      for (row in 0 until height) {
        for (column in 0 until width) {
          apart += abs(got.lumaAt(column, row) - expected.lumaAt(column, row))
        }
      }
      for (row in 0 until height / 2) {
        for (column in 0 until width / 2) {
          apart += abs(got.cbAt(column, row) - expected.cbAt(column, row))
          apart += abs(got.crAt(column, row) - expected.crAt(column, row))
        }
      }
      samples += width.toLong() * height + 2L * (width / 2) * (height / 2)
    }
    return apart.toDouble() / samples / (1 shl (bits - EIGHT_BITS))
  }

  private fun frameAt(
    video: File,
    at: Duration,
    bits: Int,
  ): FrameCodes = if (bits == TEN_BITS) tenBitFrameCodesAt(video, at) else eightBitFrameCodesAt(video, at)

  private fun colourTagOf(video: File): List<Int> {
    val extractor = MediaExtractor()
    try {
      extractor.setDataSource(video.path)
      val format =
        (0 until extractor.trackCount)
          .map(extractor::getTrackFormat)
          .first { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
      return listOf(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.KEY_COLOR_RANGE).map {
        if (format.containsKey(it)) format.getInteger(it) else UNTAGGED
      }
    } finally {
      extractor.release()
    }
  }

  private fun edit(
    clip: Clip,
    effects: List<EffectSpec> = emptyList(),
    fill: Fill = Fill.Black,
  ): Composition = Composition(listOf(Track(listOf(clip))), effects = effects + readback.spec, fill = fill)

  private fun fadeThrough(
    first: String = CLIP,
    second: String = CLIP_B,
  ): Composition =
    compositionOf {
      clip(probe.fixture(first))
      clip(probe.fixture(second)) { transitionIn(TransitionKind.FadeThrough(COLOUR), FADE) }
      effects(listOf(readback.spec))
    }

  private fun mixPosition(): Composition =
    compositionOf {
      clip(probe.fixture(CLIP)) { effects { crop(AspectRatio.Portrait, fit = Fit.Contain) } }
      clip(probe.fixture(CLIP_B)) {
        effects { crop(AspectRatio.Portrait, fit = Fit.Contain) }
        transitionIn(TransitionKind.FadeThrough(COLOUR), FADE)
        transitionOut(TransitionKind.FadeThrough(COLOUR), FADE)
      }
      fill(Fill.Solid(ArgbColor.White))
      frame(OutputFrame.Fixed(LANDSCAPE))
      effects(listOf(Invert(), probe.watermark(Corner.TopEnd), readback.spec))
    }

  private fun offColour(
    frame: Bitmap,
    columns: IntRange,
    rows: IntRange,
  ): List<Pair<Int, Int>> =
    rows.flatMap { row ->
      columns.mapNotNull { column ->
        val pixel = frame.getPixel(column, row)
        val apart =
          maxOf(
            abs(Color.red(pixel) - COLOUR.red),
            abs(Color.green(pixel) - COLOUR.green),
            abs(Color.blue(pixel) - COLOUR.blue),
          )
        (column to row).takeIf { apart > AUTHORED_TOLERANCE }
      }
    }

  private fun wipeAgainstColour(name: String = CLIP): Composition =
    compositionOf {
      clip(probe.fixture(name)) {
        transitionIn(TransitionKind.Wipe(TransitionEdge.Start), WIPE)
        transitionOut(TransitionKind.Wipe(TransitionEdge.Start), WIPE)
      }
      fill(Fill.Solid(COLOUR))
      effects(listOf(readback.spec))
    }

  private fun detailedPicture(): File {
    val file = File(probe.context.cacheDir, "route_detailed.png")
    if (file.exists()) return file
    val pixels =
      IntArray(PICTURE_WIDTH * PICTURE_HEIGHT) { at ->
        val x = at % PICTURE_WIDTH
        val y = at / PICTURE_WIDTH
        val checker = if ((x / CHECKER + y / CHECKER) % 2 == 0) CHECKER_LIGHT else CHECKER_DARK
        val red = x * MAX_CODE / PICTURE_WIDTH
        val green = y * MAX_CODE / PICTURE_HEIGHT
        OPAQUE or (red shl RED_SHIFT) or (green shl GREEN_SHIFT) or checker
      }
    val bitmap = Bitmap.createBitmap(pixels, PICTURE_WIDTH, PICTURE_HEIGHT, Bitmap.Config.ARGB_8888)
    file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    return file
  }

  private companion object {
    const val TAG = "RouteIdentity"

    const val ROUTE_GL_THREAD = "DefaultGlFrameProcessor"
    const val KEEP_EVERY = 7
    const val KEEP_AT_MOST = 10
    const val EIGHT_BITS = 8
    const val TEN_BITS = 10
    const val UNTAGGED = -1

    const val CLIP_24FPS = "android_export_24fps.mp4"
    const val HALF_SATURATION = 0.5f
    const val SMALL_HEIGHT = 180
    const val BLUR_RADIUS = 0.05f
    const val AUTHORED_TOLERANCE = 8
    val LANDSCAPE = Size(640, 360)

    const val SD_WIDTH = 640
    const val SD_HEIGHT = 480
    val SD_BARS =
      listOf(
        floatArrayOf(0.75f, 0.5f, 0.25f),
        floatArrayOf(0.2f, 0.6f, 0.4f),
        floatArrayOf(0.3f, 0.3f, 0.7f),
        floatArrayOf(0.6f, 0.2f, 0.5f),
      )

    const val PICTURE_WIDTH = 640
    const val PICTURE_HEIGHT = 360
    const val CHECKER = 8
    const val CHECKER_LIGHT = 0xC0
    const val CHECKER_DARK = 0x30
    const val MAX_CODE = 255
    const val OPAQUE = 0xFF shl 24
    const val RED_SHIFT = 16
    const val GREEN_SHIFT = 8
    const val PNG_QUALITY = 100

    val COLOUR = ArgbColor(0xFF2060C0.toInt())
    val FADE = 800.milliseconds
    val WIPE = 400.milliseconds
    val RATE = FrameRate.of(30)
    val SPEC = ExportSpec(heightPx = 360, frameRate = RATE, videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE))
    val KEPT_SPEC = SPEC.withHdr(HdrMode.KeepHdr)
    val TONE_MAPPED_SPEC = SPEC.withHdr(HdrMode.ToneMapToSdr)
  }
}
