package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.overlay.stillSampling
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.still.androidStillClamp
import dev.jordond.filmstrip.media3.internal.still.deviceStillTexture
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.test.AnimatedGifs
import dev.jordond.filmstrip.test.AnimatedPictures
import dev.jordond.filmstrip.test.AnimatedPictures.Op
import dev.jordond.filmstrip.test.AnimatedWebps
import dev.jordond.filmstrip.test.IccPictures
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.test.OverlayPixels.pngOf
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class AndroidStillMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aGifStillExportsAsItsFirstFrame() =
    runTest(timeout = TIMEOUT) {
      val size = AnimatedPictures.CANVAS
      val gif =
        AnimatedGifs.bytes(
          size,
          listOf(
            Op(0, 0, AnimatedPictures.Tiles.solid(size.width, size.height, FIRST)),
            Op(0, 0, AnimatedPictures.Tiles.solid(size.width, size.height, SECOND)),
          ),
          loops = 0,
        )

      val frame = exportedFrame(gif)

      withClue("the middle of a GIF still") { frame.centre().assertNear(FIRST) }
    }

  @Test
  fun anAnimatedWebpStillExportsAsItsFirstFrame() =
    runTest(timeout = TIMEOUT) {
      val webp = AnimatedWebps.bytes(AnimatedPictures.CANVAS, AnimatedPictures.SHARED)

      val frame = exportedFrame(webp)

      val x = (RED_PROBE.first / AnimatedPictures.CANVAS.width.toFloat() * frame.width).toInt()
      val y = (RED_PROBE.second / AnimatedPictures.CANVAS.height.toFloat() * frame.height).toInt()
      withClue("a texel only the first frame paints") { frame.getPixel(x, y).assertNear(0xFFE02020.toInt()) }
    }

  @Test
  fun aJpegStillExportsUprightAtEveryExifTag() =
    runTest(timeout = TIMEOUT) {
      for (orientation in PictureOrientation.entries) {
        val frame = exportedFrame(OrientedPictures.taggedJpeg(quarteredJpeg(), orientation.exif))

        withClue("tag ${orientation.exif}") { frame.assertUpright(orientation) }
      }
    }

  @Test
  fun aTaggedStillLandsOnItsSrgbCodesLikeAnUntaggedOneOfThatColour() =
    runTest(timeout = TIMEOUT) {
      val misses =
        IccPictures.ALL.mapNotNull { picture ->
          val tagged = picture.pngOf(SWATCH)
          val expected = pictureSrgbCodes(pictureColor(tagged), intArrayOf(picture.texel))[0]
          val read = exportedFrame(tagged).centre()
          val want = exportedFrame(pngOf(SWATCH, expected)).centre()
          val off = CHANNELS.maxOf { abs(channel(read, it) - channel(want, it)) }
          "$picture read ${read.hex()}, reference ${want.hex()}, $off codes off"
            .takeIf { off > STILL_EXPORT_CODE_TOLERANCE }
        }

      withClue(misses.joinToString("\n")) { misses.shouldBeEmpty() }
    }

  @Test
  fun aStillPastTheDeviceTextureSideExportsScaledAndReportsTheClamp() =
    runTest(timeout = TIMEOUT) {
      val texture = deviceStillTexture()
      val width = texture.side + OVERSIZE
      val wide = flatPngOf(Size(width, WIDE_HEIGHT), OVERSIZE_CODES)
      val still = MediaSource.Image(ImageSource.ofBytes(wide), STILL_LENGTH)
      val plan = probe.plan(Composition(listOf(Track(listOf(Clip(still))))), ExportSpec(heightPx = FRAME_HEIGHT))

      val finished = probe.finish(plan)

      val stored = Size(width, WIDE_HEIGHT)
      val landed = stillSampling(stored, texture.target).target
      val clamps = finished.adjustments.filter { it.kind == AdjustmentKind.EffectApproximated }
      clamps.map { it.message } shouldBe listOf(androidStillClamp(stored, landed, texture).message)
      val file = File(finished.output.shouldBeInstanceOf<MediaOutput.File>().path)
      withClue(
        "the middle of the scaled still",
      ) { probe.frame(file, STILL_LENGTH / 2).centre().assertNear(OVERSIZE_CODES) }
      file.delete()
    }

  private suspend fun exportedFrame(bytes: ByteArray): Bitmap {
    val still = MediaSource.Image(ImageSource.ofBytes(bytes), STILL_LENGTH)
    val plan = probe.plan(Composition(listOf(Track(listOf(Clip(still))))), ExportSpec(heightPx = FRAME_HEIGHT))
    val file = probe.export(plan)
    return probe.frame(file, STILL_LENGTH / 2).also { file.delete() }
  }

  private fun Bitmap.assertUpright(orientation: PictureOrientation) {
    val shown = orientation.orientedSize(STORED)
    for (fy in listOf(NEAR, FAR)) {
      for (fx in listOf(NEAR, FAR)) {
        val x = (fx * shown.width).toInt()
        val y = (fy * shown.height).toInt()
        val source = orientation.sourceOf(x, y, shown)
        val quadrant =
          (if (source.y >= STORED.height / 2) 2 else 0) + (if (source.x >= STORED.width / 2) 1 else 0)
        withClue("($fx, $fy)") {
          getPixel((fx * width).toInt(), (fy * height).toInt()).assertNear(OrientedPictures.QUADRANTS[quadrant])
        }
      }
    }
  }

  private fun Int.assertNear(expected: Int) {
    val off = CHANNELS.maxOf { abs(channel(this, it) - channel(expected, it)) }
    withClue("${hex()} where ${expected.hex()} was drawn, $off codes off") {
      off shouldBeLessThanOrEqual STILL_QUADRANT_TOLERANCE
    }
  }

  private fun Bitmap.centre(): Int = getPixel(width / 2, height / 2)

  private fun channel(
    argb: Int,
    shift: Int,
  ): Int = (argb ushr shift) and BYTE

  private fun Int.hex(): String = "#" + toUInt().toString(HEX).padStart(HEX_DIGITS, '0')

  private fun quarteredJpeg(): ByteArray {
    val bitmap = Bitmap.createBitmap(STORED.width, STORED.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint()
    val halfWidth = STORED.width / 2f
    val halfHeight = STORED.height / 2f
    OrientedPictures.QUADRANTS.forEachIndexed { index, argb ->
      paint.color = argb
      val left = if (index % 2 == 0) 0f else halfWidth
      val top = if (index / 2 == 0) 0f else halfHeight
      canvas.drawRect(left, top, left + halfWidth, top + halfHeight, paint)
    }
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
    bitmap.recycle()
    return out.toByteArray()
  }

  private companion object {
    val CHANNELS = listOf(16, 8, 0)
    val STILL_LENGTH: Duration = 1.seconds
    val STORED = Size(96, 64)
    val SWATCH = Size(24, 16)
    val RED_PROBE = 10 to 8
    const val FRAME_HEIGHT = 64
    const val OVERSIZE = 64
    const val WIDE_HEIGHT = 520
    val OVERSIZE_CODES = 0xFF3080C0.toInt()
    const val JPEG_QUALITY = 100
    const val NEAR = 0.25f
    const val FAR = 0.75f
    const val BYTE = 0xFF
    const val HEX = 16
    const val HEX_DIGITS = 8
    val FIRST = 0xFFE02020.toInt()
    val SECOND = 0xFF20C020.toInt()
  }
}
