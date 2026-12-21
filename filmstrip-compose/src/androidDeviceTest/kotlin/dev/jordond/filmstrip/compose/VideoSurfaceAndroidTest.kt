package dev.jordond.filmstrip.compose

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.installContext
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.VideoPlayer
import dev.jordond.filmstrip.player.playerBackend
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.geometry.Size as ComposeSize

@OptIn(ExperimentalTestApi::class)
class VideoSurfaceAndroidTest {
  @Test
  fun aPlayerWithNoMedia3BackendLaysOutAnEmptyBoxOfItsSize() =
    runAndroidComposeUiTest<ComponentActivity> {
      val filmstrip = filmstripWith(RecordingEngine())
      setContent {
        val player = rememberVideoPlayer(filmstrip, testComposition("surface.mp4"))
        VideoSurface(player, Modifier.pixelSize(BOX).testTag(SURFACE))
      }
      waitForIdle()

      onNodeWithTag(SURFACE).fetchSemanticsNode().size shouldBe BOX
      surfaceViews().shouldBeEmpty()
    }

  @Test
  fun fitSizesTheViewToTheLetterboxAndCentresIt() =
    runAndroidComposeUiTest<ComponentActivity> {
      showFakeSurface(ContentScale.Fit)

      val view = surfaceViews().single()
      view.size() shouldBe expectedSize(ContentScale.Fit)
      offsetFromBox(view) shouldBe expectedOffset(ContentScale.Fit)
    }

  @Test
  fun cropOverflowsTheBoxOnOneAxisAndCentresTheOverflow() =
    runAndroidComposeUiTest<ComponentActivity> {
      showFakeSurface(ContentScale.Crop)

      val view = surfaceViews().single()
      view.size() shouldBe expectedSize(ContentScale.Crop)
      offsetFromBox(view) shouldBe expectedOffset(ContentScale.Crop)
      onNodeWithTag(SURFACE).fetchSemanticsNode().size shouldBe BOX
    }

  @Test
  fun fillBoundsHandsTheViewTheWholeBox() =
    runAndroidComposeUiTest<ComponentActivity> {
      showFakeSurface(ContentScale.FillBounds)

      surfaceViews().single().size() shouldBe BOX
    }

  @Test
  fun anUnboundedWidthSizesTheViewFromTheHeightAlone() =
    runAndroidComposeUiTest<ComponentActivity> {
      val engine = RecordingEngine()
      val filmstrip = filmstripWith(ViewTargetEngine(engine))
      var contentScale by mutableStateOf(ContentScale.Fit)
      setContent {
        val player = rememberVideoPlayer(filmstrip, testComposition("surface.mp4"))
        Row(Modifier.pixelHeight(BOX.height).horizontalScroll(rememberScrollState())) {
          VideoSurface(player, Modifier.testTag(SURFACE), contentScale = contentScale)
        }
      }
      engine.reportPreviewInfo(previewInfo(OUTPUT))
      waitForIdle()

      val available = ComposeSize(Float.POSITIVE_INFINITY, BOX.height.toFloat())
      val fit =
        videoContentRect(
          OUTPUT,
          available,
          ContentScale.Fit,
          Alignment.Center,
          LayoutDirection.Ltr,
        ).size.rounded()
      surfaceViews().single().size() shouldBe fit

      contentScale = ContentScale.Crop
      waitForIdle()
      surfaceViews().single().size() shouldBe fit
    }

  @Test
  fun aMedia3PlayerRendersIntoTheSurfaceAndAgainOnceItReturns() =
    runAndroidComposeUiTest<ComponentActivity> {
      Filmstrip.installContext(context)
      val filmstrip = Filmstrip { playerBackend() }
      val composition = fixtureComposition()
      val firstFrames = mutableListOf<PlaybackEvent>()
      var shown by mutableStateOf(true)
      lateinit var player: VideoPlayer
      lateinit var state: VideoSurfaceState
      setContent {
        player = rememberVideoPlayer(filmstrip, composition)
        state = rememberVideoSurfaceState(player)
        PlaybackEventEffect(player) { event -> if (event is PlaybackEvent.FirstFrameRendered) firstFrames += event }
        if (shown) VideoSurface(player, Modifier.pixelSize(BOX))
      }
      waitUntil("the preview to become ready", BUDGET_MILLIS) { player.state.value.status == PlaybackStatus.Ready }
      runOnUiThread { player.play() }
      waitUntil("a first frame to lift the shutter", BUDGET_MILLIS) { !state.coverSurface }

      state.outputSize shouldBe FIXTURE_FRAME
      surfaceViews().single().size() shouldBe rectOf(FIXTURE_FRAME, ContentScale.Fit).size.rounded()
      firstFrames shouldHaveSize 1

      runOnUiThread { player.pause() }
      shown = false
      waitForIdle()
      surfaceViews().shouldBeEmpty()

      shown = true
      runOnUiThread { player.play() }
      waitUntil("the returned surface to render", BUDGET_MILLIS) { firstFrames.size == 2 }
      surfaceViews() shouldHaveSize 1
    }

  @Test
  fun aTextureLaysOutTheRectanglesTheDefaultDoes() =
    runAndroidComposeUiTest<ComponentActivity> {
      val engine = RecordingEngine()
      val filmstrip = filmstripWith(ViewTargetEngine(engine))
      var scale by mutableStateOf(ContentScale.Fit)
      setContent {
        val player = rememberVideoPlayer(filmstrip, testComposition("surface.mp4"))
        VideoSurface(player, Modifier.pixelSize(BOX).testTag(SURFACE), scale, type = VideoSurfaceType.Texture)
      }
      engine.reportPreviewInfo(previewInfo(OUTPUT))

      for (each in listOf(ContentScale.Fit, ContentScale.Crop)) {
        scale = each
        waitForIdle()

        val view = textureViews().single()
        view.size() shouldBe expectedSize(each)
        offsetFromBox(view) shouldBe expectedOffset(each)
      }
      scale = ContentScale.FillBounds
      waitForIdle()

      textureViews().single().size() shouldBe BOX
      surfaceViews().shouldBeEmpty()
    }

  @Test
  fun cropAtTopStartPlacesTheViewAtTheBoxOriginOnBothTypes() =
    runAndroidComposeUiTest<ComponentActivity> {
      val engine = RecordingEngine()
      val filmstrip = filmstripWith(ViewTargetEngine(engine))
      var type by mutableStateOf(VideoSurfaceType.Default)
      setContent {
        val player = rememberVideoPlayer(filmstrip, testComposition("surface.mp4"))
        VideoSurface(player, Modifier.pixelSize(BOX).testTag(SURFACE), ContentScale.Crop, Alignment.TopStart, type)
      }
      engine.reportPreviewInfo(previewInfo(OUTPUT))
      waitForIdle()

      val surface = surfaceViews().single()
      surface.size() shouldBe expectedSize(ContentScale.Crop, Alignment.TopStart)
      offsetFromBox(surface) shouldBe expectedOffset(ContentScale.Crop, Alignment.TopStart)

      type = VideoSurfaceType.Texture
      waitForIdle()

      val texture = textureViews().single()
      texture.size() shouldBe expectedSize(ContentScale.Crop, Alignment.TopStart)
      offsetFromBox(texture) shouldBe expectedOffset(ContentScale.Crop, Alignment.TopStart)
    }

  @Test
  fun aCropOverflowShowsNothingPastTheBoxOnTheDefaultSurface() = overflowStaysInTheBox(VideoSurfaceType.Default)

  @Test
  fun aCropOverflowShowsNothingPastTheBoxOnATexture() = overflowStaysInTheBox(VideoSurfaceType.Texture)

  private fun overflowStaysInTheBox(type: VideoSurfaceType) =
    runAndroidComposeUiTest<ComponentActivity> {
      Filmstrip.installContext(context)
      val filmstrip = Filmstrip { playerBackend() }
      val composition = fixtureComposition()
      lateinit var player: VideoPlayer
      lateinit var state: VideoSurfaceState
      setContent {
        player = rememberVideoPlayer(filmstrip, composition)
        state = rememberVideoSurfaceState(player)
        Box(Modifier.fillMaxSize().background(BESIDE), contentAlignment = Alignment.CenterStart) {
          Box(Modifier.pixelSize(OVERFLOW_BOX).testTag(SURFACE)) {
            VideoSurface(player, Modifier.fillMaxSize(), ContentScale.Crop, Alignment.TopStart, type)
          }
        }
      }
      waitUntil("the preview to become ready", BUDGET_MILLIS) { player.state.value.status == PlaybackStatus.Ready }
      runOnUiThread { player.play() }
      waitUntil("a first frame to lift the shutter", BUDGET_MILLIS) { !state.coverSurface }
      runOnUiThread { player.pause() }
      Thread.sleep(COMPOSITED_MILLIS)

      val box = onNodeWithTag(SURFACE).fetchSemanticsNode().boundsInWindow
      val origin = IntArray(2).also { activity!!.window.decorView.getLocationOnScreen(it) }
      val left = origin[0] + box.left.roundToInt()
      val top = origin[1] + box.top.roundToInt() + INSET
      val bottom = origin[1] + box.bottom.roundToInt() - INSET
      val screen =
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().copy(
          Bitmap.Config.ARGB_8888,
          false,
        )
      val inside = screen.pixels(Rect(left + INSET, top, left + OVERFLOW_BOX.width - INSET, bottom))
      val beside =
        screen.pixels(
          Rect(left + OVERFLOW_BOX.width + INSET, top, left + OVERFLOW_BOX.width + INSET + STRIP, bottom),
        )
      val besideArgb = BESIDE.toArgb()

      withClue("the box itself shows no video, so the read proves nothing") {
        (inside.maxOf(::luma) - inside.minOf(::luma)) shouldBeGreaterThan FLAT_SPREAD
      }
      val worst =
        beside.maxOf { pixel ->
          CHANNEL_SHIFTS.maxOf { shift -> abs(((pixel shr shift) and BYTE) - ((besideArgb shr shift) and BYTE)) }
        }
      withClue("$type showed the picture past its box, worst channel off by $worst") {
        worst shouldBeLessThan BESIDE_TOLERANCE
      }
    }

  @Test
  fun aComposableOverATextureBlendsWithTheVideo() =
    runAndroidComposeUiTest<ComponentActivity> {
      Filmstrip.installContext(context)
      val filmstrip = Filmstrip { playerBackend() }
      val composition = fixtureComposition()
      var covered by mutableStateOf(false)
      lateinit var player: VideoPlayer
      lateinit var state: VideoSurfaceState
      setContent {
        player = rememberVideoPlayer(filmstrip, composition)
        state = rememberVideoSurfaceState(player)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
          Box(Modifier.pixelSize(BOX).testTag(SURFACE)) {
            VideoSurface(player, Modifier.fillMaxSize(), type = VideoSurfaceType.Texture)
            if (covered) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = HALF)))
          }
        }
      }
      waitUntil("the preview to become ready", BUDGET_MILLIS) { player.state.value.status == PlaybackStatus.Ready }
      runOnUiThread { player.play() }
      waitUntil("a first frame to lift the shutter", BUDGET_MILLIS) { !state.coverSurface }
      runOnUiThread { player.pause() }
      Thread.sleep(COMPOSITED_MILLIS)

      val bare = videoPixels()
      withClue("the window's own picture holds no video, only a flat hole") {
        (bare.maxOf(::luma) - bare.minOf(::luma)) shouldBeGreaterThan FLAT_SPREAD
      }

      covered = true
      waitForIdle()
      Thread.sleep(COMPOSITED_MILLIS)
      val blended = videoPixels()

      val error =
        bare.indices.sumOf { index ->
          CHANNEL_SHIFTS.sumOf { shift ->
            val video = (bare[index] shr shift) and BYTE
            val shown = (blended[index] shr shift) and BYTE
            abs(shown - (video + BYTE) / 2)
          }
        } / (bare.size * CHANNEL_SHIFTS.size).toDouble()
      withClue(
        "the cover did not blend with the video under it, bare luma ${bare.map(::luma).average()} " +
          "under the cover ${blended.map(::luma).average()}",
      ) { error shouldBeLessThan BLEND_TOLERANCE }
    }

  private fun AndroidComposeUiTest<ComponentActivity>.videoPixels(): IntArray {
    val box = onNodeWithTag(SURFACE).fetchSemanticsNode().boundsInWindow
    val video = rectOf(FIXTURE_FRAME, ContentScale.Fit)
    val left = box.left.roundToInt() + video.left.roundToInt() + INSET
    val top = box.top.roundToInt() + video.top.roundToInt() + INSET
    val size = video.size.rounded()
    return windowPixels(Rect(left, top, left + size.width - 2 * INSET, top + size.height - 2 * INSET))
  }

  private fun AndroidComposeUiTest<ComponentActivity>.windowPixels(area: Rect): IntArray {
    val window = activity?.window ?: fail("the host activity never started")
    val decor = window.decorView
    withClue("the surface lies outside the window, which is ${decor.width} by ${decor.height}") {
      Rect(0, 0, decor.width, decor.height).contains(area).shouldBeTrue()
    }
    val bitmap = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
    val answered = CountDownLatch(1)
    var status = PixelCopy.ERROR_UNKNOWN
    PixelCopy.request(
      window,
      area,
      bitmap,
      { result ->
        status = result
        answered.countDown()
      },
      Handler(Looper.getMainLooper()),
    )
    if (!answered.await(BUDGET_MILLIS, TimeUnit.MILLISECONDS)) fail("PixelCopy off the window never answered")
    if (status != PixelCopy.SUCCESS) fail("PixelCopy off the window answered $status")
    return IntArray(bitmap.width * bitmap.height).also {
      bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }
  }

  private fun Bitmap.pixels(area: Rect): IntArray =
    IntArray(area.width() * area.height()).also {
      getPixels(it, 0, area.width(), area.left, area.top, area.width(), area.height())
    }

  private fun luma(color: Int): Int = CHANNEL_SHIFTS.sumOf { (color shr it) and BYTE } / CHANNEL_SHIFTS.size

  private fun AndroidComposeUiTest<ComponentActivity>.textureViews(): List<TextureView> {
    val root = activity?.window?.decorView ?: fail("the host activity never started")
    return root.descendants().filterIsInstance<TextureView>().toList()
  }

  private fun AndroidComposeUiTest<ComponentActivity>.showFakeSurface(contentScale: ContentScale) {
    val engine = RecordingEngine()
    val filmstrip = filmstripWith(ViewTargetEngine(engine))
    setContent {
      val player = rememberVideoPlayer(filmstrip, testComposition("surface.mp4"))
      VideoSurface(player, Modifier.pixelSize(BOX).testTag(SURFACE), contentScale)
    }
    engine.reportPreviewInfo(previewInfo(OUTPUT))
    waitForIdle()
  }

  private fun AndroidComposeUiTest<ComponentActivity>.surfaceViews(): List<SurfaceView> {
    val root = activity?.window?.decorView ?: fail("the host activity never started")
    return root.descendants().filterIsInstance<SurfaceView>().toList()
  }

  private fun AndroidComposeUiTest<ComponentActivity>.offsetFromBox(view: View): IntSize {
    val box = onNodeWithTag(SURFACE).fetchSemanticsNode().boundsInWindow
    val location = IntArray(2).also { view.getLocationInWindow(it) }
    return IntSize(location[0] - box.left.roundToInt(), location[1] - box.top.roundToInt())
  }

  private fun View.descendants(): Sequence<View> =
    sequence {
      yield(this@descendants)
      if (this@descendants is ViewGroup) {
        for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
      }
    }

  private fun View.size(): IntSize = IntSize(width, height)

  private fun expectedSize(
    contentScale: ContentScale,
    alignment: Alignment = Alignment.Center,
  ): IntSize = rectOf(OUTPUT, contentScale, alignment).size.rounded()

  private fun expectedOffset(
    contentScale: ContentScale,
    alignment: Alignment = Alignment.Center,
  ): IntSize = rectOf(OUTPUT, contentScale, alignment).topLeft.let { IntSize(it.x.roundToInt(), it.y.roundToInt()) }

  private fun rectOf(
    source: Size,
    contentScale: ContentScale,
    alignment: Alignment = Alignment.Center,
  ): ComposeRect = videoContentRect(source, BOX.toCompose(), contentScale, alignment, LayoutDirection.Ltr)

  private fun ComposeSize.rounded(): IntSize = IntSize(width.roundToInt(), height.roundToInt())

  private fun IntSize.toCompose(): ComposeSize = ComposeSize(width.toFloat(), height.toFloat())

  private fun Modifier.pixelSize(size: IntSize): Modifier =
    layout { measurable, _ ->
      val placeable = measurable.measure(Constraints.fixed(size.width, size.height))
      layout(size.width, size.height) { placeable.place(0, 0) }
    }

  private fun Modifier.pixelHeight(height: Int): Modifier =
    layout { measurable, constraints ->
      val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
      layout(placeable.width, height) { placeable.place(0, 0) }
    }

  private fun fixtureComposition(): Composition {
    val file = File(context.cacheDir, FIXTURE)
    if (!file.exists()) {
      val loader = javaClass.classLoader ?: fail("the test APK has no class loader")
      val stream = loader.getResourceAsStream(FIXTURE) ?: fail("$FIXTURE was not packaged into the test APK")
      stream.use { input -> file.writeAtomically { input.copyTo(it) } }
    }
    val clip = Clip(MediaSource.ofPath(file.path), TimeRange.of(Duration.ZERO, FIXTURE_LENGTH))
    return Composition(listOf(Track(listOf(clip))))
  }

  private companion object {
    const val SURFACE = "surface"
    const val FIXTURE = "android_export_a.mp4"
    const val BUDGET_MILLIS = 30_000L

    const val HALF = 0.5f
    const val BYTE = 0xFF
    val CHANNEL_SHIFTS = listOf(16, 8, 0)
    const val INSET = 4
    const val STRIP = 96
    const val BESIDE_TOLERANCE = 16
    val BESIDE = Color(0xFFFF00FF)

    const val COMPOSITED_MILLIS = 700L

    const val FLAT_SPREAD = 32

    const val BLEND_TOLERANCE = 6.0

    val BOX = IntSize(300, 300)
    val OVERFLOW_BOX = IntSize(200, 200)
    val OUTPUT = Size(1920, 1080)
    val FIXTURE_FRAME = Size(640, 360)
    val FIXTURE_LENGTH: Duration = 1500.milliseconds

    val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
  }
}
