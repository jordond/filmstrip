package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.EffectsBuilder
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Contrast
import dev.jordond.filmstrip.effects.color.Saturation
import dev.jordond.filmstrip.effects.color.brightness
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.transform
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.geometry.flip
import dev.jordond.filmstrip.effects.geometry.rotate
import dev.jordond.filmstrip.effects.overlay.imageOverlay
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.FlipAxis
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleEffectHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `the marker lands in the corner it names`() =
    runTest(timeout = TIMEOUT) {
      val source = fixture(SOURCE)

      val plain = exported(source, "marker-plain", marked = false) {}
      val marked = exported(source, "marker", marked = true) {}

      withClue("no marker in the corner it was given") {
        (marked.gainedOver(plain, TOP_START) > COVERED).shouldBeTrue()
      }
      withClue("the marker reached the far corner") { (marked.gainedOver(plain, TOP_END) < UNTOUCHED).shouldBeTrue() }
    }

  @Test
  fun `a horizontal flip mirrors the frame left to right`() =
    runTest(timeout = TIMEOUT) {
      val source = fixture(SOURCE)

      val plain = exported(source, "flip-h-plain", marked = false) { flip(FlipAxis.Horizontal) }
      val marked = exported(source, "flip-h", marked = true) { flip(FlipAxis.Horizontal) }

      withClue("the marker did not cross to the other side") {
        (marked.gainedOver(plain, TOP_END) > COVERED).shouldBeTrue()
      }
      withClue("the marker stayed on the side it started") {
        (marked.gainedOver(plain, TOP_START) < UNTOUCHED).shouldBeTrue()
      }
    }

  @Test
  fun `a vertical flip mirrors the frame top to bottom`() =
    runTest(timeout = TIMEOUT) {
      val source = fixture(SOURCE)

      val plain = exported(source, "flip-v-plain", marked = false) { flip(FlipAxis.Vertical) }
      val marked = exported(source, "flip-v", marked = true) { flip(FlipAxis.Vertical) }

      withClue("the marker did not cross to the bottom") {
        (marked.gainedOver(plain, BOTTOM_START) > COVERED).shouldBeTrue()
      }
      withClue("the marker stayed at the top") { (marked.gainedOver(plain, TOP_START) < UNTOUCHED).shouldBeTrue() }
    }

  @Test
  fun `a quarter turn carries the frame round`() =
    runTest(timeout = TIMEOUT) {
      val source = fixture(SOURCE)

      val plain = exported(source, "rotate-plain", marked = false) { rotate(QUARTER_TURN) }
      val marked = exported(source, "rotate", marked = true) { rotate(QUARTER_TURN) }

      withClue("a quarter turn of a landscape clip is portrait") {
        (marked.probe.height > marked.probe.width).shouldBeTrue()
      }
      withClue("the marker did not turn with the frame") {
        (marked.gainedOver(plain, BOTTOM_START) > COVERED).shouldBeTrue()
      }
      withClue("the marker stayed where it was") { (marked.gainedOver(plain, TOP_START) < UNTOUCHED).shouldBeTrue() }
    }

  @Test
  fun `a crop rect keeps the half it named and drops the other`() =
    runTest(timeout = TIMEOUT) {
      val source = fixture(SOURCE)

      val keptPlain = exported(source, "rect-kept-plain", marked = false) { crop(LEFT_HALF) }
      val kept = exported(source, "rect-kept", marked = true) { crop(LEFT_HALF) }
      val droppedPlain = exported(source, "rect-dropped-plain", marked = false) { crop(RIGHT_HALF) }
      val dropped = exported(source, "rect-dropped", marked = true) { crop(RIGHT_HALF) }

      withClue("the half holding the marker lost it") {
        (kept.gainedOver(keptPlain, TOP_START) > COVERED).shouldBeTrue()
      }
      withClue("the marker survived a crop past it") {
        (dropped.gainedOver(droppedPlain, TOP_START) < UNTOUCHED).shouldBeTrue()
      }
    }

  @Test
  fun `a crop rect takes the frame down to the region it named`() =
    runTest(timeout = TIMEOUT) {
      val source = fixture(SOURCE)

      val cropped = exported(source, "rect-frame", marked = false) { crop(LEFT_HALF) }

      withClue("half of a landscape frame came out ${cropped.probe.width}x${cropped.probe.height}") {
        (cropped.probe.height > cropped.probe.width).shouldBeTrue()
      }
    }

  @Test
  fun `halving brightness halves the signal`() =
    runTest(timeout = TIMEOUT) {
      val source = fixture(SOURCE)

      val full = exported(source, "brightness-full", marked = false) {}
      val half = exported(source, "brightness-half", marked = false) { brightness(HALF) }

      val lit = full.codesAtCentre().sum()
      val dimmed = half.codesAtCentre().sum()
      val ratio = dimmed / lit
      withClue("half brightness read $dimmed against $lit at full, a ratio of $ratio") {
        (ratio in HALF - SIGNAL_DRIFT..HALF + SIGNAL_DRIFT).shouldBeTrue()
      }
    }

  @Test
  fun `a contrast stretches every channel about mid grey`() =
    runTest(timeout = TIMEOUT) {
      assertLowers(Contrast(FIRMER), "contrast")
    }

  @Test
  fun `a saturation pulls every channel towards its own grey`() =
    runTest(timeout = TIMEOUT) {
      assertLowers(Saturation(MUTED), "saturation")
    }

  @Test
  fun `a contrast of zero paints the frame mid grey`() =
    runTest(timeout = TIMEOUT) {
      val flat = photoCentre("contrast-flat") { add(Contrast(0f)) }
      val grey = floatArrayOf(MID_GREY, MID_GREY, MID_GREY).inProbeCodes()

      assertClose(flat, grey, "a frame at zero contrast")
    }

  private suspend fun assertLowers(
    spec: EffectSpec,
    name: String,
  ) {
    val plain = photoCentre("$name-plain") {}
    val graded = photoCentre(name) { add(spec) }

    val matrix = checkNotNull(colorMatrixOf(spec)) { "$name is not a color matrix" }
    val codes = plain.inBufferCodes()
    val expected = matrix.transform(codes[0], codes[1], codes[2]).inProbeCodes()

    withClue("$name asks for $expected from $plain") {
      (distance(expected, plain) > CHANNELS * CHANNEL_DRIFT).shouldBeTrue()
    }
    listOf(
      "red" to graded.first - expected.first,
      "green" to graded.second - expected.second,
      "blue" to graded.third - expected.third,
    ).forEach { (channel, off) ->
      withClue("$name read $graded and the matrix asks for $expected from a plain $plain, $channel off by $off") {
        (abs(off) <= CHANNEL_DRIFT).shouldBeTrue()
      }
    }
  }

  private suspend fun photoCentre(
    name: String,
    onComposition: EffectsBuilder.() -> Unit,
  ): Triple<Int, Int, Int> {
    val composition =
      compositionOf {
        image(ImageSource.ofPath(photoFile()), PHOTO)
        effects(onComposition)
      }

    val output = temporaryPath(name)
    export(composition, output)
    return frameOf(output, PHOTO * MIDDLE).average(CENTRE, CENTRE).also { remove(output) }
  }

  private fun photoFile(): String = photoFixture("filmstrip-apple-effect-photo", PHOTO_SIZE, PHOTO_COLOR)

  private suspend fun exported(
    source: String,
    name: String,
    marked: Boolean,
    onComposition: EffectsBuilder.() -> Unit,
  ): Frame {
    val composition =
      compositionOf {
        clip(MediaSource.ofPath(source)) {
          trim(0.seconds, 1.seconds)
          if (marked) {
            effects { imageOverlay(ImageSource.ofBytes(ORANGE_PNG), Corner.TopStart, MARGIN, BADGE_SCALE) }
          }
        }
        effects(onComposition)
      }

    val output = temporaryPath(name)
    export(composition, output)
    return Frame(frameOf(output)).also { remove(output) }
  }

  private suspend fun export(
    composition: Composition,
    output: String,
  ) {
    withContext(Dispatchers.Default) {
      val statuses = filmstrip.export(composition, SPEC, MediaSink.ofPath(output)).toList()
      when (val finished = statuses.last()) {
        is ExportStatus.Failure -> error(finished.error.message)
        else -> finished.shouldBeInstanceOf<ExportStatus.Success>()
      }
    }
  }

  private fun Frame.codesAtCentre(): FloatArray = probe.average(CENTRE, CENTRE).inBufferCodes()

  private class Frame(
    val probe: FrameProbe,
  ) {
    fun gainedOver(
      plain: Frame,
      region: Region,
    ): Float = badgeFraction(region) - plain.badgeFraction(region)

    private fun badgeFraction(region: Region): Float {
      var hits = 0
      for (row in 0 until CELLS) {
        for (column in 0 until CELLS) {
          val x = region.left + (region.right - region.left) * (column + 0.5f) / CELLS
          val y = region.top + (region.bottom - region.top) * (row + 0.5f) / CELLS
          if (isBadgeAt(x, y)) hits++
        }
      }
      return hits.toFloat() / (CELLS * CELLS)
    }

    private fun isBadgeAt(
      x: Float,
      y: Float,
    ): Boolean {
      val (red, green, blue) = probe.average(x, y)
      return red - green in CHANNEL_GAP && green - blue in CHANNEL_GAP && red - blue > CHANNEL_SPAN
    }
  }

  private class Region(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
  )

  private fun temporaryPath(name: String): String = TestScratch.directory + "filmstrip-apple-effect-$name.mp4"

  private fun remove(path: String) {
    NSFileManager.defaultManager.removeItemAtPath(path, error = null)
  }

  private companion object {
    const val SOURCE = "apple_export_a.mp4"
    val TIMEOUT = 2.seconds * 60
    val SPEC = ExportSpec(heightPx = 180, videoRate = VideoRate.Fixed(COLOR_READ_BITRATE))

    const val QUARTER_TURN = 90
    const val HALF = 0.5f
    const val CENTRE = 0.5f
    const val MID_GREY = 0.5f
    const val CHANNELS = 3

    const val FIRMER = 1.5f
    const val MUTED = 0.5f

    val PHOTO = 1.seconds
    const val MIDDLE = 0.4
    val PHOTO_SIZE = Size(640, 360)

    val PHOTO_COLOR = Triple(0x66, 0x99, 0xCC)

    const val CHANNEL_DRIFT = 6

    val LEFT_HALF = NormalizedRect(0f, 0f, 0.5f, 1f)
    val RIGHT_HALF = NormalizedRect(0.5f, 0f, 1f, 1f)

    const val BADGE_SCALE = 0.3f
    const val MARGIN = 0.02f

    val ORANGE_PNG =
      (
        "89504e470d0a1a0a0000000d4948445200000004000000040806000000" +
          "a9f19e7e000000124944415478da63f8dfc3f01f1933902e00006a2f28a1" +
          "8abdc82d0000000049454e44ae426082"
      ).decodeHex()

    val TOP_START = Region(0f, 0f, 0.3f, 0.3f)
    val TOP_END = Region(0.7f, 0f, 1f, 0.3f)
    val BOTTOM_START = Region(0f, 0.7f, 0.3f, 1f)

    const val CELLS = 6
    val CHANNEL_GAP = 40..190
    const val CHANNEL_SPAN = 140

    const val COVERED = 0.6f
    const val UNTOUCHED = 0.1f

    const val SIGNAL_DRIFT = 0.05f

    fun String.decodeHex(): ByteArray =
      ByteArray(length / 2) { index ->
        ((this[index * 2].digitToInt(HEX) shl 4) or this[index * 2 + 1].digitToInt(HEX)).toByte()
      }

    const val HEX = 16
  }
}
