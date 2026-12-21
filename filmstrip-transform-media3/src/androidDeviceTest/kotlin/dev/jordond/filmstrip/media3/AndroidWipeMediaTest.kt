package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Color
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.evaluator
import dev.jordond.filmstrip.color.ycbcrReading
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.eightBitFrameCodesAt
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidWipeMediaTest {
  private val probe = Media3ExportProbe(Media3RoutePicker.Device)
  private val rate = FrameRate.of(RATE)
  private val spec =
    ExportSpec(
      heightPx = PICTURE.height,
      videoRate = VideoRate.Fixed(Bitrate.mbps(DETAIL_MBPS)),
    ).withFrameRate(rate).withKeyFrameInterval(outputSlotTime(1, rate))

  @Test
  fun aWipeSwitchesPixelsAtTheSharedEdgeFromEachSide() = runTest(timeout = TIMEOUT) { assertEveryEdge(Shape.Wipe) }

  @Test
  fun aSlideCarriesTheLaterSideByTheSharedOffsetFromEachSide() =
    runTest(timeout = TIMEOUT) { assertEveryEdge(Shape.Slide) }

  @Test
  fun aPushCarriesBothSidesByTheSharedOffsetFromEachSide() = runTest(timeout = TIMEOUT) { assertEveryEdge(Shape.Push) }

  @Test
  fun theSlotsOneOutsideEachWindowAreTheFramesOfTheSameEditWithNoTransition() =
    runTest(timeout = TIMEOUT) {
      val plain = probe.export(edit(null), spec)
      Shape.entries.forEach { shape ->
        listOf(TransitionEdge.Start, TransitionEdge.Bottom).forEach { from ->
          val moved = probe.export(edit(shape.kind(from)), spec)
          listOf(IN_WINDOW.last + 1, OUT_WINDOW.first - 1).forEach { slot ->
            val (worst, where) = largestDifference(frameAt(moved, slot), frameAt(plain, slot))
            withClue("$shape from $from slot $slot differs from the edit with no transition, at $where") {
              worst shouldBe 0
            }
          }
        }
      }
    }

  private suspend fun assertEveryEdge(shape: Shape) {
    withClue("the colour must sit well below every picture luma") {
      (PICTURE_FLOOR - lumaOf(COLOUR.argb) > MIN_GAP) shouldBe true
    }
    TransitionEdge.entries.forEach { from ->
      val file = probe.export(edit(shape.kind(from)), spec)
      val picture = frameAt(file, PICTURE_SLOT)
      val colour = frameAt(file, OUT_WINDOW.last).getPixel(PICTURE.width / 2, PICTURE.height / 2)
      listOf(true, false).forEach { clipIsLater ->
        val window = if (clipIsLater) IN_WINDOW else OUT_WINDOW
        val extent = if (from.isVertical()) PICTURE.height else PICTURE.width
        val slots = middleSlots(shape, window, extent)
        val edges = slots.map { edgeAt(shape, it, window, extent) }
        withClue("$shape from $from, the slots $slots at edges $edges must cover an even and an odd edge") {
          edges.any { it % 2 == 0 } shouldBe true
          edges.any { it % 2 == 1 } shouldBe true
        }
        slots.forEach { slot ->
          val read = frameAt(file, slot)
          val model = Model(shape, from, edgeAt(shape, slot, window, extent), clipIsLater)
          val what = "$shape from $from clipIsLater $clipIsLater slot $slot"
          assertSeam(read, picture, colour, model, what)
          assertInterior(read, picture, colour, model, what)
        }
      }
    }
  }

  private fun middleSlots(
    shape: Shape,
    window: LongRange,
    extent: Int,
  ): List<Long> {
    val inside = window.filter { edgeAt(shape, it, window, extent) in extent / 5..extent * 4 / 5 }
    val even = inside.first { edgeAt(shape, it, window, extent) % 2 == 0 }
    val odd = inside.first { edgeAt(shape, it, window, extent) % 2 == 1 }
    val after = maxOf(even, odd) + 1
    return listOf(even, odd, after).distinct()
  }

  private fun edgeAt(
    shape: Shape,
    slot: Long,
    window: LongRange,
    extent: Int,
  ): Int {
    val progress = transitionProgressAt(slot, window, Easing.EaseInOut)
    return when (shape) {
      Shape.Wipe -> wipeEdgePx(progress, extent)
      Shape.Slide, Shape.Push -> slideOffsetPx(progress, extent)
    }
  }

  private fun assertSeam(
    read: Bitmap,
    picture: Bitmap,
    colour: Int,
    model: Model,
    what: String,
  ) {
    val lateral = if (model.vertical) PICTURE.width / 2 else PICTURE.height / 2
    listOf(model.edge - 1, model.edge).forEach { d ->
      val (x, y) = model.pixelAt(d, lateral)
      val expected = lumaOf(model.expected(x, y, picture, colour))
      val other = if (expected == lumaOf(colour)) lumaOf(picture.getPixel(x, y)) else lumaOf(colour)
      val got = lumaOf(read.getPixel(x, y))
      withClue("$what, the pixel at distance $d from the edge reads luma $got, not the $expected it expects") {
        (abs(got - expected) < abs(got - other)) shouldBe true
      }
    }
  }

  private fun assertInterior(
    read: Bitmap,
    picture: Bitmap,
    colour: Int,
    model: Model,
    what: String,
  ) {
    val errors = IntArray(BIASES.size)
    var checked = 0
    for (y in 0 until PICTURE.height step GRID_Y) {
      for (x in 0 until PICTURE.width step GRID_X) {
        if (!model.isInterior(x, y)) continue
        checked++
        val got = lumaOf(read.getPixel(x, y))
        BIASES.forEachIndexed { index, bias ->
          errors[index] += abs(got - lumaOf(model.expected(x, y, picture, colour, bias)))
        }
      }
    }
    checked shouldBeGreaterThan MIN_CHECKED
    val own = errors[BIASES.indexOf(0)]
    withClue("$what, the summed error over $checked pixels by bias ${BIASES.zip(errors.toList())}") {
      (own <= checked * DEVICE_ENCODER_MEAN_LUMA_ERROR) shouldBe true
      BIASES.forEachIndexed { index, bias -> if (bias != 0) (errors[index] > own) shouldBe true }
    }
  }

  private fun largestDifference(
    a: Bitmap,
    b: Bitmap,
  ): Pair<Int, String> {
    var worst = 0
    var where = ""
    for (y in 0 until PICTURE.height) {
      for (x in 0 until PICTURE.width) {
        if (!isPlain(x, y)) continue
        val gap = abs(lumaOf(a.getPixel(x, y)) - lumaOf(b.getPixel(x, y)))
        if (gap > worst) {
          worst = gap
          where = "$x,$y reads ${lumaOf(a.getPixel(x, y))} against ${lumaOf(b.getPixel(x, y))}"
        }
      }
    }
    return worst to where
  }

  private fun frameAt(
    file: File,
    slot: Long,
  ): Bitmap {
    val codes = eightBitFrameCodesAt(file, outputSlotTime(slot, rate))
    withClue("slot $slot must come back at the picture's own size, the encoder took another") {
      codes.size shouldBe PICTURE
    }
    val frame = Bitmap.createBitmap(PICTURE.width, PICTURE.height, Bitmap.Config.ARGB_8888)
    val rgb = DoubleArray(CHANNELS)
    for (y in 0 until PICTURE.height) {
      for (x in 0 until PICTURE.width) {
        BT709.rgb(codes.lumaAt(x, y), codes.cbAt(x / 2, y / 2), codes.crAt(x / 2, y / 2), rgb)
        frame.setPixel(x, y, Color.rgb(levelOf(rgb[0]), levelOf(rgb[1]), levelOf(rgb[2])))
      }
    }
    return frame
  }

  private fun levelOf(channel: Double): Int = (channel * MAX_LEVEL).roundToInt()

  private fun edit(kind: TransitionKind?): Composition {
    val image = MediaSource.Image(ImageSource.ofPath(pictureFile().path), CLIP_LENGTH)
    return compositionOf {
      clip(image) {
        if (kind != null) {
          transitionIn(Transition(kind, WINDOW, Easing.EaseInOut))
          transitionOut(Transition(kind, WINDOW, Easing.EaseInOut))
        }
      }
      fill(Fill.Solid(COLOUR))
      frame(OutputFrame.Fixed(PICTURE))
    }
  }

  private fun pictureFile(): File {
    val file = File(probe.context.cacheDir, "wipe-diagonal-${PICTURE.width}x${PICTURE.height}.png")
    if (file.exists()) return file
    val bitmap = Bitmap.createBitmap(PICTURE.width, PICTURE.height, Bitmap.Config.ARGB_8888)
    for (y in 0 until PICTURE.height) {
      for (x in 0 until PICTURE.width) {
        bitmap.setPixel(x, y, Color.rgb(sawtooth(x + y), sawtooth(x + y), sawtooth(x + y)))
      }
    }
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    return file
  }

  private fun TransitionEdge.isVertical() = this == TransitionEdge.Top || this == TransitionEdge.Bottom

  private enum class Shape {
    Wipe,
    Slide,
    Push,
    ;

    fun kind(from: TransitionEdge): TransitionKind =
      when (this) {
        Wipe -> TransitionKind.Wipe(from)
        Slide -> TransitionKind.Slide(from)
        Push -> TransitionKind.Push(from)
      }
  }

  private class Model(
    val shape: Shape,
    from: TransitionEdge,
    val edge: Int,
    val clipIsLater: Boolean,
  ) {
    val vertical = from == TransitionEdge.Top || from == TransitionEdge.Bottom
    private val reversed = from == TransitionEdge.End || from == TransitionEdge.Bottom
    private val extent = if (vertical) PICTURE.height else PICTURE.width

    fun pixelAt(
      d: Int,
      lateral: Int,
    ): Pair<Int, Int> {
      val along = if (reversed) extent - 1 - d else d
      return if (vertical) lateral to along else along to lateral
    }

    fun isInterior(
      x: Int,
      y: Int,
    ): Boolean {
      if (abs(distanceOf(x, y) - edge) < SEAM_MARGIN) return false
      if (x < BORDER || y < BORDER || x >= PICTURE.width - BORDER || y >= PICTURE.height - BORDER) return false
      val source = sourceOf(x, y) ?: return true
      return source.first in 1 until PICTURE.width - 1 && source.second in 1 until PICTURE.height - 1 &&
        isPlain(source.first, source.second)
    }

    fun expected(
      x: Int,
      y: Int,
      picture: Bitmap,
      colour: Int,
      bias: Int = 0,
    ): Int {
      val source = sourceOf(x, y, bias) ?: return colour
      return picture.getPixel(source.first, source.second)
    }

    private fun distanceOf(
      x: Int,
      y: Int,
    ): Int {
      val along = if (vertical) y else x
      return if (reversed) extent - 1 - along else along
    }

    private fun sourceOf(
      x: Int,
      y: Int,
      bias: Int = 0,
    ): Pair<Int, Int>? {
      val d = distanceOf(x, y)
      val later = d < edge
      if (later != clipIsLater) return null
      val sourceD =
        when {
          later && shape != Shape.Wipe -> d + extent - edge
          !later && shape == Shape.Push -> d - edge
          else -> d
        }
      val along = (if (reversed) extent - 1 - sourceD else sourceD) + bias
      return if (vertical) x to along else along to y
    }
  }

  private companion object {
    fun isPlain(
      x: Int,
      y: Int,
    ): Boolean = (x + y) % SAWTOOTH_PERIOD in WRAP_MARGIN..SAWTOOTH_PERIOD - 1 - WRAP_MARGIN

    fun lumaOf(argb: Int): Int =
      (LUMA_RED * Color.red(argb) + LUMA_GREEN * Color.green(argb) + LUMA_BLUE * Color.blue(argb)) / LUMA_SCALE

    val BT709 = ycbcrReading(BT709_CODE, BT709_CODE, BT709_CODE).evaluator(EIGHT_BITS, fullRange = false)
    const val BT709_CODE = 1
    const val EIGHT_BITS = 8
    const val CHANNELS = 3
    const val MAX_LEVEL = 255
    const val RATE = 25
    const val DETAIL_MBPS = 20
    val PICTURE = Size(272, 160)
    val COLOUR = ArgbColor(0xFF080810.toInt())
    val WINDOW = 400.milliseconds
    val CLIP_LENGTH = 1200.milliseconds
    val IN_WINDOW = 0L..9L
    val OUT_WINDOW = 20L..29L
    const val PICTURE_SLOT = 15L
    const val SAWTOOTH_PERIOD = 8
    const val SAWTOOTH_STEP = 15
    const val PICTURE_FLOOR = 140
    const val WRAP_MARGIN = 2
    const val LUMA_RED = 299
    const val LUMA_GREEN = 587
    const val LUMA_BLUE = 114
    const val LUMA_SCALE = 1000
    const val PNG_QUALITY = 100
    const val MIN_GAP = 100
    const val BORDER = 2
    const val DEVICE_ENCODER_MEAN_LUMA_ERROR = 6
    val BIASES = listOf(-1, 0, 1)
    const val SEAM_MARGIN = 3
    const val GRID_X = 7
    const val GRID_Y = 5
    const val MIN_CHECKED = 40

    fun sawtooth(index: Int): Int = PICTURE_FLOOR + (index % SAWTOOTH_PERIOD) * SAWTOOTH_STEP
  }
}
