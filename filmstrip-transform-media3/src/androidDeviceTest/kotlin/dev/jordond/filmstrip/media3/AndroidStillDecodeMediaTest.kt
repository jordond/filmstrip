package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.os.Build
import dev.jordond.filmstrip.effects.overlay.StillBitmap
import dev.jordond.filmstrip.effects.overlay.StillTarget
import dev.jordond.filmstrip.effects.overlay.decodeStillBitmap
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media3.internal.still.StillLimits
import dev.jordond.filmstrip.media3.internal.still.decodeStill
import dev.jordond.filmstrip.test.AvifColorPictures
import dev.jordond.filmstrip.test.CicpTag
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import kotlin.test.Test

class AndroidStillDecodeMediaTest {
  @Test
  fun aHalfAlphaPictureKeepsItsStraightColourAndItsAlphaEdgeWhenResampledToTheTarget() {
    val upright =
      decodeStillBitmap(halfAlphaPng(), StillTarget(TARGET_SIDE, Long.MAX_VALUE))
        .shouldBeInstanceOf<StillBitmap.Upright>()
    val bitmap = upright.bitmap

    upright.scaledFrom shouldBe Size(WIDTH, HEIGHT)
    Size(bitmap.width, bitmap.height) shouldBe Size(TARGET_SIDE, HEIGHT * TARGET_SIDE / WIDTH)
    val edge = bitmap.width / 2
    withClue("the opaque side up to the edge") { bitmap.getPixel(edge - 1, 1).alpha() shouldBe OPAQUE }
    withClue("the half alpha side from the edge") {
      bitmap.getPixel(edge, 1).alpha() shouldBeInRange
        (HALF - 1)..(HALF + 1)
    }
    for (x in listOf(10, edge - 10, edge + 10, bitmap.width - 10)) {
      val texel = bitmap.getPixel(x, 1)
      val sourceX = x * WIDTH / TARGET_SIDE
      withClue("x $x, alpha ${texel.alpha()}") {
        texel.red() shouldBeInRange (redAt(sourceX) - COLOUR_SLACK)..(redAt(sourceX) + COLOUR_SLACK)
        texel.green() shouldBeInRange (GREEN - COLOUR_SLACK)..(GREEN + COLOUR_SLACK)
        texel.blue() shouldBeInRange (BLUE - COLOUR_SLACK)..(BLUE + COLOUR_SLACK)
      }
    }
  }

  @Test
  fun aPictureWithinTheTargetIsNotReduced() {
    val upright =
      decodeStillBitmap(halfAlphaPng(), StillTarget(WIDTH, Long.MAX_VALUE))
        .shouldBeInstanceOf<StillBitmap.Upright>()

    upright.scaledFrom shouldBe null
    Size(upright.bitmap.width, upright.bitmap.height) shouldBe Size(WIDTH, HEIGHT)
  }

  @Test
  fun aTwelveBitAvifStillReportsTheEightBitCutThroughTheStillLimits() {
    assumeTrue(
      "Android's AVIF decoder draws a twelve-bit AVIF only on API 36",
      Build.VERSION.SDK_INT == AVIF_TWELVE_BIT_API,
    )
    val limits = StillLimits()

    decodeStill(AvifColorPictures.twelveBit(CicpTag(BT709, SRGB_TRANSFER, BT709, true)).bytes(), limits)

    limits
      .reported()
      .map { it.message }
      .any { "twelve-bit" in it }
      .shouldBeTrue()
  }

  private fun halfAlphaPng(): ByteArray {
    val argb =
      IntArray(WIDTH * HEIGHT) { at ->
        val x = at % WIDTH
        val alpha = if (x < WIDTH / 2) OPAQUE else HALF
        (alpha shl ALPHA_SHIFT) or (redAt(x) shl RED_SHIFT) or (GREEN shl GREEN_SHIFT) or BLUE
      }
    val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    bitmap.isPremultiplied = false
    bitmap.setPixels(argb, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    bitmap.recycle()
    return out.toByteArray()
  }

  private fun redAt(x: Int): Int = x * BYTE / WIDTH

  private fun Int.alpha(): Int = this ushr ALPHA_SHIFT

  private fun Int.red(): Int = (this shr RED_SHIFT) and BYTE

  private fun Int.green(): Int = (this shr GREEN_SHIFT) and BYTE

  private fun Int.blue(): Int = this and BYTE

  private companion object {
    const val AVIF_TWELVE_BIT_API = 36
    const val BT709 = 1
    const val SRGB_TRANSFER = 13
    const val WIDTH = 3000
    const val HEIGHT = 40
    const val TARGET_SIDE = 1000
    const val OPAQUE = 255
    const val HALF = 128
    const val GREEN = 100
    const val BLUE = 200
    const val BYTE = 255
    const val COLOUR_SLACK = 2
    const val ALPHA_SHIFT = 24
    const val RED_SHIFT = 16
    const val GREEN_SHIFT = 8
  }
}
