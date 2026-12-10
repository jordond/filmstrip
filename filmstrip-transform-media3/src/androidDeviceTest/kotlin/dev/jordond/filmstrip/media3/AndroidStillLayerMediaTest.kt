package dev.jordond.filmstrip.media3

import android.graphics.Color
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionBuilder
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.overlay.stillSampling
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.still.androidStillClamp
import dev.jordond.filmstrip.media3.internal.still.deviceStillTexture
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.test.IccPictures
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerPlacementOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.resolve.layerSlotsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class AndroidStillLayerMediaTest {
  private val probe = Media3ExportProbe(Media3RoutePicker.Device)
  private val rate = FrameRate.of(RATE)
  private val spec = ExportSpec().withFrameRate(rate)

  @Test
  fun aStillLayersEdgesLandOnItsRectAtAnEvenAndAnOddOffsetAndLeaveThePrimaryOutside() =
    runTest(timeout = TIMEOUT) {
      listOf(RECT, ODD).forEach { rect ->
        val pixels = pixelsOf(rect)
        val read = exported(layered(flat(LIGHT, size = Size(pixels.width, pixels.height)), rect = rect))
        val middleX = (pixels.left + pixels.right) / 2
        val middleY = (pixels.top + pixels.bottom) / 2
        listOf(
          pixels.left to middleY,
          pixels.right - 1 to middleY,
          middleX to pixels.top,
          middleX to pixels.bottom - 1,
        ).forEach { (x, y) -> assertNear(read.code(MIDDLE_SLOT, x, y), LIGHT_CODE, "inside $rect at $x, $y") }
        listOf(
          pixels.left - 1 to middleY,
          pixels.right to middleY,
          middleX to pixels.top - 1,
          middleX to pixels.bottom,
        ).forEach { (x, y) -> assertNear(read.code(MIDDLE_SLOT, x, y), DARK_CODE, "outside $rect at $x, $y") }
      }
    }

  @Test
  fun aTranslucentStillLayerMixesTheSharedCodeAtAHalfAndAThird() =
    runTest(timeout = TIMEOUT) {
      val under = exported(compositionOf { primary() }).code(MIDDLE_SLOT)
      val over = exported(layered(flat(LIGHT))).code(MIDDLE_SLOT)
      abs(over - under) shouldBeGreaterThan MIN_CONTRAST
      listOf(HALF, THIRD).forEach { opacity ->
        val mixed = exported(layered(flat(LIGHT), opacity)).code(MIDDLE_SLOT)
        assertNear(mixed, dissolvedCode(under, over, layerWeightOf(opacity)), "opacity $opacity")
      }
    }

  @Test
  fun aStillLayerWithAlphaMixesByItsAlphaAndTheLayersOpacity() =
    runTest(timeout = TIMEOUT) {
      val under = exported(compositionOf { primary() }).code(MIDDLE_SLOT)
      val over = exported(layered(flat(LIGHT))).code(MIDDLE_SLOT)
      val mixed = exported(layered(flat(HALF_LIGHT), HALF)).code(MIDDLE_SLOT)
      assertNear(
        mixed,
        dissolvedCode(under, over, layerWeightOf(HALF, (HALF_LIGHT.argb ushr ALPHA_SHIFT) / BYTE_MAX)),
        "a half transparent still",
      )
    }

  @Test
  fun aStillLayerShowsUprightAtEveryTagOfAQuarterTurnAndAMirrorInsideBarsAndUnderACrop() =
    runTest(timeout = TIMEOUT) {
      listOf(1, 2, 5, 6).forEach { exif ->
        val orientation = PictureOrientation.ofExif(exif)
        val bytes =
          if (exif == 1) OrientedPictures.png() else OrientedPictures.taggedPng(OrientedPictures.png(), exif)
        val shown = orientation.orientedSize(OrientedPictures.SIZE)
        listOf(emptyList<EffectSpec>(), CROP).forEach { effects ->
          val read =
            exported(layered(Clip(MediaSource.Image(ImageSource.ofBytes(bytes), PRIMARY_LENGTH), effects = effects)))
          val placement = layerPlacementOf(shown, listOf(effects), layerRectOf(LayerPlacement(RECT), SIZE), SIZE)
          val kept = placement.drawnSize
          val offsetX = (shown.width - kept.width) / 2.0
          val offsetY = (shown.height - kept.height) / 2.0
          val left = placement.drawnRect.left * SIZE.width
          val top = placement.drawnRect.top * SIZE.height
          val width = (placement.drawnRect.right - placement.drawnRect.left) * SIZE.width
          val height = (placement.drawnRect.bottom - placement.drawnRect.top) * SIZE.height
          for (fy in listOf(NEAR, FAR)) {
            for (fx in listOf(NEAR, FAR)) {
              val source =
                orientation.sourceOf(
                  (fx * kept.width + offsetX).toInt(),
                  (fy * kept.height + offsetY).toInt(),
                  shown,
                )
              val quadrant =
                (if (source.y >= OrientedPictures.SIZE.height / 2) 2 else 0) +
                  (if (source.x >= OrientedPictures.SIZE.width / 2) 1 else 0)
              val argb = OrientedPictures.QUADRANTS[quadrant]
              val pixel = read.pixel(MIDDLE_SLOT, (left + fx * width).toInt(), (top + fy * height).toInt())
              withClue(
                "tag $exif effects=$effects at ($fx, $fy) read ${Integer.toHexString(
                  pixel,
                )} against ${Integer.toHexString(argb)}",
              ) {
                val tolerance = if (effects.isEmpty()) COLOUR_TOLERANCE else CROPPED_TOLERANCE
                abs(Color.red(pixel) - Color.red(argb)) shouldBeLessThanOrEqual tolerance
                abs(Color.green(pixel) - Color.green(argb)) shouldBeLessThanOrEqual tolerance
                abs(Color.blue(pixel) - Color.blue(argb)) shouldBeLessThanOrEqual tolerance
              }
            }
          }
        }
      }
    }

  @Test
  fun aDisplayP3StillLayerIsDrawnInTheSrgbCodesCoreConvertsItTo() =
    runTest(timeout = TIMEOUT) {
      val picture = IccPictures.DISPLAY_P3
      val pixels = pixelsOf(RECT)
      val bytes = picture.pngOf(Size(pixels.width, pixels.height))
      val argb = pictureSrgbCodes(pictureColor(bytes), intArrayOf(picture.texel)).single()

      val read = exported(layered(MediaSource.Image(ImageSource.ofBytes(bytes), PRIMARY_LENGTH)))

      val pixel = read.pixel(MIDDLE_SLOT, SIZE.width / 2, SIZE.height / 2)
      withClue("read ${Integer.toHexString(pixel)} against ${Integer.toHexString(argb)}") {
        abs(Color.red(pixel) - Color.red(argb)) shouldBeLessThanOrEqual COLOUR_TOLERANCE
        abs(Color.green(pixel) - Color.green(argb)) shouldBeLessThanOrEqual COLOUR_TOLERANCE
        abs(Color.blue(pixel) - Color.blue(argb)) shouldBeLessThanOrEqual COLOUR_TOLERANCE
      }
    }

  @Test
  fun aStillLayerIsLaidInTimeAndHoldsUnderATrimAndASpeed() =
    runTest(timeout = TIMEOUT) {
      val alone = exported(compositionOf { primary() })

      fun timed(
        start: Duration,
        trim: TimeRange,
      ) = compositionOf {
        primary()
        track {
          start(start)
          placement(RECT, 1f)
          clip(Clip(flat(LIGHT, 2_000.milliseconds), trim = trim, speed = ClipSpeed.Constant(2.0)))
        }
      }

      listOf(
        timed(LAYER_START, TimeRange.of(500.milliseconds, 1_000.milliseconds)),
        timed(Duration.ZERO, TimeRange.of(500.milliseconds, 1_500.milliseconds)),
      ).forEach { composition ->
        val run = layerSlots(composition)
        val read = exported(composition)
        listOf(run.first - 1, run.last + 1).filter { it >= 0 && it < PRIMARY_SLOTS }.forEach { slot ->
          assertNear(read.code(slot.toInt()), alone.code(slot.toInt()), "slot $slot outside $run")
        }
        listOf(run.first, run.last).forEach { slot ->
          assertNear(read.code(slot.toInt()), LIGHT_CODE, "slot $slot inside $run")
        }
      }
    }

  @Test
  fun aLoopingLayerOfAStillAndAClipShowsEachPassAndTheStillStaysUprightOnEveryLap() =
    runTest(timeout = TIMEOUT) {
      val tagged = OrientedPictures.taggedPng(OrientedPictures.png(), ROTATED_EXIF)
      val read =
        exported(
          compositionOf {
            primary()
            track {
              placement(RECT, 1f)
              looping()
              clip(Clip(MediaSource.Image(ImageSource.ofBytes(tagged), PASS)))
              solid(TOP, PASS)
            }
          },
        )
      val pixels = pixelsOf(RECT)
      val atNear = pixels.left + (NEAR * pixels.width).toInt()
      val atFar = pixels.left + (FAR * pixels.width).toInt()
      val atTop = pixels.top + (NEAR * pixels.height).toInt()
      val atBottom = pixels.top + (FAR * pixels.height).toInt()

      listOf(1, 3).forEach { pass ->
        assertNear(read.code(PASS_SLOTS * pass + PASS_SLOTS / 2, atNear, atTop), TOP_CODE, "the solid on pass $pass")
      }
      listOf(atNear to atTop, atFar to atTop, atNear to atBottom, atFar to atBottom).forEach { (x, y) ->
        val first = read.pixel(PASS_SLOTS / 2, x, y)
        val second = read.pixel(PASS_SLOTS * 2 + PASS_SLOTS / 2, x, y)
        withClue("second lap at $x, $y read ${Integer.toHexString(second)} not ${Integer.toHexString(first)}") {
          abs(Color.red(first) - Color.red(second)) shouldBeLessThanOrEqual COLOUR_TOLERANCE
          abs(Color.green(first) - Color.green(second)) shouldBeLessThanOrEqual COLOUR_TOLERANCE
          abs(Color.blue(first) - Color.blue(second)) shouldBeLessThanOrEqual COLOUR_TOLERANCE
        }
      }
    }

  private suspend fun layerSlots(composition: Composition): LongRange =
    media3ExportEngine(
      ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
      routes = Media3RoutePicker.Device,
    ).resolve(composition, spec)
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition.tracks[1]
      .layerSlotsOf(rate)
      .single()

  @Test
  fun aStillLayerSitsUnderALaterLayerAndAStillOnAnAudioTrackDrawsNothing() =
    runTest(timeout = TIMEOUT) {
      val read =
        exported(
          compositionOf {
            primary()
            track {
              placement(RECT, 1f)
              clip(flat(LIGHT))
            }
            track(TrackContent.Video) {
              placement(NormalizedRect(0.5f, 0.25f, 1f, 0.75f), 1f)
              clip(flat(TOP, size = Size(160, 120)))
            }
            track(TrackContent.Audio) {
              clip(flat(TOP))
            }
          },
        )
      val pixels = pixelsOf(RECT)
      val middleY = (pixels.top + pixels.bottom) / 2
      assertNear(read.code(MIDDLE_SLOT, pixels.left + 4, middleY), LIGHT_CODE, "the first layer alone")
      assertNear(read.code(MIDDLE_SLOT, pixels.right - 4, middleY), TOP_CODE, "the second over the first")
      assertNear(read.code(MIDDLE_SLOT, SIZE.width / 2, SIZE.height - 4), DARK_CODE, "the primary below both")
    }

  @Test
  fun aStillLayerLiesOverAStillPrimary() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(RECT)
      val primaryStill = MediaSource.Image(ImageSource.ofBytes(OverlayPixels.pngOf(SIZE, DARK.argb)), PRIMARY_LENGTH)
      val read =
        exported(
          compositionOf {
            clip(primaryStill)
            frame(OutputFrame.Fixed(SIZE))
            track {
              placement(RECT, 1f)
              clip(flat(LIGHT))
            }
          },
        )
      val middleY = (pixels.top + pixels.bottom) / 2
      assertNear(read.code(MIDDLE_SLOT, pixels.left + 1, middleY), LIGHT_CODE, "the still layer inside")
      assertNear(read.code(MIDDLE_SLOT, pixels.left - 1, middleY), DARK_CODE, "the still primary beside it")
    }

  @Test
  fun aStillOnAnAudioTrackBesideAStillLayerLeavesThePrimarysSoundAlone() =
    runTest(timeout = TIMEOUT) {
      val sounding = MediaSource.ofPath(probe.fixtureFile().path)
      val without =
        compositionOf {
          clip(sounding)
          track {
            placement(RECT, 1f)
            clip(flat(LIGHT))
          }
        }
      val beside = Composition(without.tracks + Track(listOf(Clip(flat(TOP))), content = TrackContent.Audio))

      val alone = rmsOf(without)
      val bedded = rmsOf(beside)

      (alone > MIN_RMS) shouldBe true
      (abs(bedded - alone) <= alone * RMS_DRIFT) shouldBe true
    }

  private suspend fun rmsOf(composition: Composition): Float {
    val file = probe.export(composition, spec)
    val samples = decodeAudio(file).samples
    file.delete()
    return ToneAnalysis.rmsOver(samples, 0, samples.size)
  }

  @Test
  fun aStillLayerPastTheDeviceTextureSideDrawsScaledAndReportsTheClamp() =
    runTest(timeout = TIMEOUT) {
      val texture = deviceStillTexture()
      val stored = Size(texture.side + OVERSIZE, OVERSIZE_HEIGHT)
      val wide = MediaSource.Image(ImageSource.ofBytes(OverlayPixels.pngOf(stored, OVERSIZE_ARGB)), PRIMARY_LENGTH)

      val finished = probe.finish(probe.plan(layered(wide), spec))

      val landed = stillSampling(stored, texture.target).target
      val clamps = finished.adjustments.filter { it.kind == AdjustmentKind.EffectApproximated }
      clamps.map { it.message } shouldBe listOf(androidStillClamp(stored, landed, texture).message)
      val file = File(finished.output.shouldBeInstanceOf<MediaOutput.File>().path)
      val read = Frames(file, rate).code(MIDDLE_SLOT)
      file.delete()
      assertNear(read, OVERSIZE_CODE, "the middle of the scaled still")
    }

  private suspend fun exported(composition: Composition): Frames = Frames(probe.export(composition, spec), rate)

  private fun CompositionBuilder.primary() {
    solid(DARK, PRIMARY_LENGTH)
    frame(OutputFrame.Fixed(SIZE))
  }

  private fun layered(
    still: MediaSource.Image,
    opacity: Float = 1f,
    rect: NormalizedRect = RECT,
  ): Composition = layered(Clip(still), opacity, rect)

  private fun layered(
    still: Clip,
    opacity: Float = 1f,
    rect: NormalizedRect = RECT,
  ): Composition =
    compositionOf {
      primary()
      track {
        placement(rect, opacity)
        clip(still)
      }
    }

  private fun pixelsOf(rect: NormalizedRect): PixelRect = layerRectOf(LayerPlacement(rect), SIZE).inWholePixelsOf(SIZE)

  private fun flat(
    color: ArgbColor,
    hold: Duration = PRIMARY_LENGTH,
    size: Size = pixelsOf(RECT).let { Size(it.width, it.height) },
  ): MediaSource.Image = MediaSource.Image(ImageSource.ofBytes(OverlayPixels.pngOf(size, color.argb)), hold)

  private fun assertNear(
    actual: Int,
    expected: Int,
    clue: String,
  ) {
    withClue("$clue read $actual, expected $expected") { abs(actual - expected) shouldBeLessThanOrEqual TOLERANCE }
  }

  private class Frames(
    private val file: File,
    private val rate: FrameRate,
  ) {
    fun pixel(
      slot: Int,
      x: Int,
      y: Int,
    ): Int = eightBitFrameAt(file, outputSlotTime(slot.toLong(), rate)).getPixel(x, y)

    fun code(
      slot: Int,
      x: Int = SIZE.width / 2,
      y: Int = SIZE.height / 2,
    ): Int = Color.green(pixel(slot, x, y))
  }

  private companion object {
    const val RATE = 25
    val SIZE = Size(320, 240)
    val RECT = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val ODD = NormalizedRect(81f / 320, 61f / 240, 241f / 320, 181f / 240)
    val CROP = listOf<EffectSpec>(Crop(AspectRatio(4, 3), Fit.Crop))
    val DARK = ArgbColor(0xFF404040.toInt())
    val LIGHT = ArgbColor(0xFFC0C0C0.toInt())
    val HALF_LIGHT = ArgbColor(0x80C0C0C0.toInt())
    val TOP = ArgbColor(0xFF808080.toInt())
    const val DARK_CODE = 0x40
    const val LIGHT_CODE = 0xC0
    const val TOP_CODE = 0x80
    val PRIMARY_LENGTH = 1000.milliseconds
    val LAYER_START = 400.milliseconds
    const val MIDDLE_SLOT = 12
    const val PASS_SLOTS = 5
    const val ROTATED_EXIF = 6
    val PASS = 200.milliseconds
    const val PRIMARY_SLOTS = 25
    const val HALF = 0.5f
    const val ALPHA_SHIFT = 24
    const val BYTE_MAX = 255.0
    const val MIN_RMS = 0.01f
    const val RMS_DRIFT = 0.05f
    const val HALF_PIXEL = 0.5
    const val THIRD = 1f / 3
    const val NEAR = 0.25f
    const val FAR = 0.75f
    const val MIN_CONTRAST = 24
    const val TOLERANCE = 6
    const val COLOUR_TOLERANCE = 16
    const val CROPPED_TOLERANCE = 2 * COLOUR_TOLERANCE
    const val OVERSIZE = 64
    const val OVERSIZE_HEIGHT = 520
    const val OVERSIZE_ARGB = 0xFF3080C0.toInt()
    const val OVERSIZE_CODE = 0x80
  }
}
