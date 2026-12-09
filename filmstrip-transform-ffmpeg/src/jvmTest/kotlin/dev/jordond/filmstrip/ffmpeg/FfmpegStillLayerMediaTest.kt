package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.color.ycbcrCodes
import dev.jordond.filmstrip.color.ycbcrReading
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.stillHold
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.RampFixture
import dev.jordond.filmstrip.ffmpeg.support.StillFormat
import dev.jordond.filmstrip.ffmpeg.support.StillPictures
import dev.jordond.filmstrip.ffmpeg.support.Yuv420Frame
import dev.jordond.filmstrip.ffmpeg.support.decodedAudio
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.orientedSamples
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.test.IccPictures
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.test.ThreeAudio
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.geometry.layerPlacementOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegStillLayerMediaTest {
  private val frames = FilterFrames()
  private val fixture = FfmpegExportFixture()
  private val spec = ExportSpec().withFrameRate(FrameRate.of(RATE))
  private val rows = MediaSource.ofPath(RampFixture.Rows.write(FRAME, RATE).absolutePath)
  private val columns = MediaSource.ofPath(RampFixture.Columns.write(FRAME, RATE).absolutePath)

  private fun flat(
    color: ArgbColor,
    rect: NormalizedRect = WIDE,
    length: kotlin.time.Duration = 1.seconds,
  ): MediaSource.Image {
    val pixels = pixelsOf(rect)
    return StillPictures.source(StillPictures.flat(color, Size(pixels.width, pixels.height)), length)
  }

  private suspend fun at(
    composition: Composition,
    slot: Int,
  ): Yuv420Frame = frames.planesAt(composition, slot, spec)

  private fun layered(
    placement: LayerPlacement,
    still: MediaSource = flat(PANEL, placement.rect),
    under: MediaSource = rows,
  ): Composition =
    compositionOf {
      clip(under)
      track {
        placement(placement)
        clip(still)
      }
    }

  private fun codesOf(colour: ArgbColor): List<Int> =
    ycbcrReading(BT709, BT709, BT709)
      .ycbcrCodes(
        colour.red * WIDE_STEP,
        colour.green * WIDE_STEP,
        colour.blue * WIDE_STEP,
        bitDepth = 8,
        fullRange = false,
      ).toList()

  private fun lumaOf(colour: ArgbColor): Int = codesOf(colour)[0]

  private fun pixelsOf(rect: NormalizedRect): PixelRect =
    layerRectOf(LayerPlacement(rect), FRAME).inWholePixelsOf(FRAME)

  private fun Yuv420Frame.lumaIn(rect: PixelRect): List<Int> =
    (rect.top until rect.bottom step PROBE_STEP).flatMap { y ->
      (rect.left until rect.right step PROBE_STEP).map { x -> luma(x, y) }
    }

  private fun near(
    read: Int,
    expected: Int,
    clue: String,
  ) = withClue("$clue read $read against $expected") { abs(read - expected) shouldBeLessThanOrEqual TOLERANCE }

  private fun Yuv420Frame.assertEdges(
    rect: PixelRect,
    primary: Yuv420Frame,
    inside: Int,
    clue: String,
  ) {
    val middleX = (rect.left + rect.right) / 2
    val middleY = (rect.top + rect.bottom) / 2
    listOf(rect.left to middleY, rect.right - 1 to middleY, middleX to rect.top, middleX to rect.bottom - 1)
      .forEach { (x, y) -> near(luma(x, y), inside, "$clue inside at $x,$y") }
    listOf(rect.left - 1 to middleY, rect.right to middleY, middleX to rect.top - 1, middleX to rect.bottom)
      .forEach { (x, y) -> withClue("$clue outside at $x,$y") { luma(x, y) shouldBe primary.luma(x, y) } }
  }

  @Test
  fun `a still layer's edges land on the shared whole pixels at an even and an odd offset`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val primary = at(compositionOf { clip(rows) }, MIDDLE_SLOT)
      listOf(EVEN, ODD).forEach { rect ->
        at(layered(LayerPlacement(rect)), MIDDLE_SLOT).assertEdges(pixelsOf(rect), primary, lumaOf(PANEL), "$rect")
      }
    }

  @Test
  fun `a translucent still layer mixes the shared code at a half and a third`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(WIDE)
      val still = flat(PANEL)
      val primary = at(compositionOf { clip(rows) }, MIDDLE_SLOT).lumaIn(pixels)
      val opaque = at(layered(LayerPlacement(WIDE), still), MIDDLE_SLOT).lumaIn(pixels)
      opaque shouldNotBe primary
      listOf(0.5f, 1f / 3).forEach { opacity ->
        val mixed = at(layered(LayerPlacement(WIDE, opacity), still), MIDDLE_SLOT).lumaIn(pixels)
        withClue("opacity $opacity") {
          mixed shouldBe primary.indices.map { dissolvedCode(primary[it], opaque[it], layerWeightOf(opacity)) }
        }
      }
    }

  @Test
  fun `a still layer reads the oriented picture inside bars and under a crop`() =
    runTest(timeout = TIMEOUT) {
      val layerRect = layerRectOf(LayerPlacement(WIDE), FRAME)
      val pixels = pixelsOf(WIDE)
      listOf(1, 2, 5, 6).map { PictureOrientation.ofExif(it) }.forEach { orientation ->
        val still = StillPictures.source(StillPictures.quadrants(StillFormat.Png, orientation))
        val shown = orientation.orientedSize(OrientedPictures.SIZE)
        val expected = orientedSamples(orientation, OrientedPictures.samples(), OrientedPictures.SIZE)
        listOf(emptyList<EffectSpec>(), listOf<EffectSpec>(Crop(AspectRatio(16, 9), Fit.Crop))).forEach { effects ->
          val composition =
            compositionOf {
              clip(rows)
              track {
                placement(WIDE)
                clip(Clip(still, effects = effects))
              }
            }
          val read = at(composition, MIDDLE_SLOT)
          val placement = layerPlacementOf(shown, listOf(effects), layerRect, FRAME)
          val kept = placement.drawnSize
          val offsetX = (shown.width - kept.width) / 2.0
          val offsetY = (shown.height - kept.height) / 2.0
          val left = placement.drawnRect.left * FRAME.width
          val top = placement.drawnRect.top * FRAME.height
          val scaleX = (placement.drawnRect.right - placement.drawnRect.left) * FRAME.width / kept.width
          val scaleY = (placement.drawnRect.bottom - placement.drawnRect.top) * FRAME.height / kept.height
          var probed = 0
          for (y in 0 until shown.height) {
            for (x in 0 until shown.width) {
              val keptX = x + HALF_PIXEL - offsetX
              val keptY = y + HALF_PIXEL - offsetY
              if (keptX < 0 || keptX > kept.width || keptY < 0 || keptY > kept.height) continue
              val px = (left + keptX * scaleX).toInt()
              val py = (top + keptY * scaleY).toInt()
              if (px < pixels.left + EDGE || px >= pixels.right - EDGE) continue
              if (py < pixels.top + EDGE || py >= pixels.bottom - EDGE) continue
              probed++
              val codes = codesOf(ArgbColor(expected[y * shown.width + x]))
              withClue("$orientation effects=$effects sample $x,$y") {
                near(read.luma(px, py), codes[0], "luma")
                near(read.cb(px / 2, py / 2), codes[1], "cb")
                near(read.cr(px / 2, py / 2), codes[2], "cr")
              }
            }
          }
          withClue("$orientation effects=$effects") { (probed >= MIN_PROBED) shouldBe true }
        }
      }
    }

  @Test
  fun `a half transparent still layer mixes at its alpha times the layer weight`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(WIDE)
      val primary = at(compositionOf { clip(rows) }, MIDDLE_SLOT).lumaIn(pixels)
      val opaque = at(layered(LayerPlacement(WIDE), flat(ORANGE)), MIDDLE_SLOT).lumaIn(pixels)
      val half = flat(ArgbColor(HALF_ORANGE))
      listOf(1f, 0.5f).forEach { opacity ->
        val read = at(layered(LayerPlacement(WIDE, opacity), half), MIDDLE_SLOT).lumaIn(pixels)
        val weight = layerWeightOf(opacity, (HALF_ORANGE ushr ALPHA_SHIFT) / BYTE_MAX)
        read.indices.forEach { near(read[it], dissolvedCode(primary[it], opaque[it], weight), "opacity $opacity") }
      }
    }

  @Test
  fun `a still layer draws on its own slots and holds through trim and speed`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(EVEN)
      val primary = compositionOf { clip(rows) }
      val sped = ClipSpeed.Constant(2.0)

      fun timed(trim: TimeRange) =
        compositionOf {
          clip(rows)
          track {
            start(LAYER_START)
            placement(EVEN)
            clip(Clip(flat(PANEL, EVEN, 2.seconds), trim = trim, speed = sped))
          }
        }

      fun slotsOf(trim: TimeRange): LongRange =
        outputSlotsOf(TimeRange.of(LAYER_START, LAYER_START + stillHold(2.seconds, trim)), FrameRate.of(RATE))

      val inside = TimeRange.of(500.milliseconds, 1_000.milliseconds)
      val outlasting = TimeRange.of(500.milliseconds, 1_500.milliseconds)
      val held = at(primary, LAST_PRIMARY_SLOT)
      listOf(inside to false, outlasting to true).forEach { (trim, pastPrimary) ->
        val slots = slotsOf(trim)
        val composition = timed(trim)
        val before = (slots.first - 1).toInt()
        withClue("before ${slots.first}") {
          at(composition, before).lumaIn(FULL) shouldBe
            at(primary, before).lumaIn(FULL)
        }
        listOf(slots.first, slots.last).map { it.toInt() }.forEach { slot ->
          val under = if (slot > LAST_PRIMARY_SLOT) held else at(primary, slot)
          at(composition, slot).assertEdges(pixels, under, lumaOf(PANEL), "slot $slot of $slots")
        }
        if (!pastPrimary) {
          val after = (slots.last + 1).toInt()
          withClue(
            "after ${slots.last}",
          ) { at(composition, after).lumaIn(FULL) shouldBe at(primary, after).lumaIn(FULL) }
        }
      }
    }

  @Test
  fun `a display p3 still layer mixes the colour core converts it to`() =
    runTest(timeout = TIMEOUT) {
      val picture = IccPictures.DISPLAY_P3
      val bytes = picture.pngOf(Size(pixelsOf(WIDE).width, pixelsOf(WIDE).height))
      val expected = ArgbColor(pictureSrgbCodes(pictureColor(bytes), intArrayOf(picture.texel)).single())
      val pixels = pixelsOf(WIDE)
      val primary = at(compositionOf { clip(rows) }, MIDDLE_SLOT)
      val read = at(layered(LayerPlacement(WIDE, 0.5f), StillPictures.source(bytes)), MIDDLE_SLOT)
      val x = (pixels.left + pixels.right) / 2
      val y = (pixels.top + pixels.bottom) / 2

      near(read.luma(x, y), dissolvedCode(primary.luma(x, y), lumaOf(expected), layerWeightOf(0.5f)), "display p3")
    }

  @Test
  fun `a still layer sits under a video layer and over a still primary in list order`() =
    runTest(timeout = TIMEOUT) {
      val overlap = pixelsOf(ODD)
      val stacked =
        compositionOf {
          clip(rows)
          track {
            placement(EVEN)
            clip(flat(PANEL, EVEN))
          }
          track(TrackContent.Video) {
            placement(ODD)
            solid(TOP_PANEL, 1.seconds)
          }
        }
      near(at(stacked, MIDDLE_SLOT).luma(overlap.left, overlap.top), lumaOf(TOP_PANEL), "the video layer on top")

      val pixels = pixelsOf(EVEN)
      val stillPrimary = StillPictures.source(StillPictures.flat(ORANGE, FRAME))
      val over = layered(LayerPlacement(EVEN), flat(PANEL, EVEN), stillPrimary)
      val primary = compositionOf { clip(stillPrimary) }
      at(over, MIDDLE_SLOT).assertEdges(pixels, at(primary, MIDDLE_SLOT), lumaOf(PANEL), "over a still primary")
    }

  @Test
  fun `a preview frame inside a still layer equals the export's slot`() =
    runTest(timeout = TIMEOUT) {
      val pixels = pixelsOf(EVEN)
      val composition = layered(LayerPlacement(EVEN, 0.5f))

      listOf(INSIDE_SLOT, MIDDLE_SLOT).forEach { slot ->
        withClue("slot $slot") {
          frames.planesOpenedAt(composition, slot, spec).lumaIn(pixels) shouldBe at(composition, slot).lumaIn(pixels)
        }
      }
    }

  @Test
  fun `a still on an audio track beside a still layer draws nothing`() =
    runTest(timeout = TIMEOUT) {
      val bed = Track(listOf(Clip(flat(TOP_PANEL, EVEN))), content = TrackContent.Audio)
      val without = layered(LayerPlacement(EVEN))
      val with = Composition(without.tracks + bed)

      at(with, MIDDLE_SLOT).lumaIn(FULL) shouldBe at(without, MIDDLE_SLOT).lumaIn(FULL)
    }

  @Test
  fun `a still on an audio track beside a still layer leaves the primary's sound alone`() =
    runTest(timeout = TIMEOUT) {
      val sounding = MediaSource.ofPath(File(fixture.fixtures, ThreeAudio.FILE_NAME).absolutePath)
      val without = layered(LayerPlacement(EVEN), flat(PANEL, EVEN), sounding)
      val bed = Track(listOf(Clip(flat(TOP_PANEL, EVEN))), content = TrackContent.Audio)

      val alone = rmsOf(soundOf(without))
      val beside = rmsOf(soundOf(Composition(without.tracks + bed)))

      (alone > MIN_RMS) shouldBe true
      abs(beside - alone) shouldBeLessThanOrEqual (alone * RMS_DRIFT)
    }

  private suspend fun soundOf(composition: Composition): FloatArray {
    val output = File.createTempFile("filmstrip-bed", ".mp4").also { it.delete() }
    try {
      val finished =
        fixture.filmstrip
          .export(
            composition,
            ExportSpec(),
            MediaSink.ofPath(output.absolutePath),
          ).toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      return decodedAudio(output.absolutePath)
    } finally {
      output.delete()
    }
  }

  private fun rmsOf(samples: FloatArray): Float = ToneAnalysis.rmsOver(samples, 0, samples.size)

  private companion object {
    const val RATE = 25
    const val MIDDLE_SLOT = 12
    const val INSIDE_SLOT = 8
    const val LAST_PRIMARY_SLOT = 24
    const val PROBE_STEP = 5
    const val TOLERANCE = 2
    const val EDGE = 3
    const val MIN_PROBED = 6
    const val HALF_PIXEL = 0.5
    const val MIN_RMS = 0.01f
    const val RMS_DRIFT = 0.05f
    const val ALPHA_SHIFT = 24
    const val BYTE_MAX = 255.0
    const val BT709 = 1
    const val WIDE_STEP = 257
    val LAYER_START = 200.milliseconds
    val FRAME = Size(320, 180)
    val FULL = PixelRect(0, 0, 320, 180)
    val EVEN = NormalizedRect(80f / 320, 36f / 180, 240f / 320, 144f / 180)
    val ODD = NormalizedRect(161f / 320, 91f / 180, 301f / 320, 171f / 180)
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val PANEL = ArgbColor(0xFFE0E0E0.toInt())
    val TOP_PANEL = ArgbColor(0xFF303030.toInt())
    val ORANGE = ArgbColor(0xFFE07020.toInt())
    const val HALF_ORANGE = 0x80E07020.toInt()
  }
}
