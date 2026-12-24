package dev.jordond.filmstrip.media3.internal

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.GLES20
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.BaseGlShaderProgram
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.media3.ReadPicture
import dev.jordond.filmstrip.media3.differenceFrom
import dev.jordond.filmstrip.media3.internal.preview.HELD_WITHOUT_REFERENCE
import dev.jordond.filmstrip.media3.smearedAs
import dev.jordond.filmstrip.transform.internal.FootageAlpha
import dev.jordond.filmstrip.transform.internal.shutterScale
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

class ShutterHeadMediaTest {
  private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
  private val textures = mutableListOf<Int>()
  private lateinit var display: EGLDisplay
  private lateinit var context: EGLContext

  @BeforeTest
  fun focus() {
    display = GlUtil.getDefaultEglDisplay()
    context = GlUtil.createEglContext(display)
    GlUtil.createFocusedPlaceholderEglSurface(context, display)
  }

  @AfterTest
  fun release() {
    textures.forEach(GlUtil::deleteTexture)
    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
    GlUtil.destroyEglContext(display, context)
  }

  @Test
  fun aSkippedFrameIsBlurredAsFarAsTheFrameBeforeIt() {
    val (_, shown, skipped) = drawn(true, 0 to slot(0), 1 to slot(1), 1 to slot(1) + 1)

    differenceOf(shown, sharp(1)) shouldBeGreaterThan TOLD_APART
    differenceOf(skipped, shown) shouldBeLessThan SAME
  }

  @Test
  fun aSkippedFrameThatIsNeverShownStaysSharp() {
    val (_, _, skipped) = drawn(false, 0 to slot(0), 1 to slot(1), 1 to slot(1) + 1)

    differenceOf(skipped, sharp(1)) shouldBeLessThan SAME
  }

  @Test
  fun aFrameAfterADroppedOneIsStillBlurred() {
    val (_, shown) = drawn(true, 0 to slot(0), 2 to slot(2))

    differenceOf(shown, sharp(2)) shouldBeGreaterThan TOLD_APART
  }

  @Test
  fun aDraggedStrengthIsDrawnFromTheNextFrame() {
    val strengths = listOf(FULL_SHUTTER, FULL_SHUTTER / 4, FULL_SHUTTER / 2, FULL_SHUTTER)
    val plain = List(strengths.size, ::sharp)
    val dragged =
      drawn(false, *Array(strengths.size) { it to slot(it) }) { head, frame ->
        checkNotNull(head.swapTo(head(strengths[frame], drawsSkipped = false))).install()
      }

    for (frame in 1 until strengths.size) {
      val scale = shutterScale(strengths[frame], slot(frame).microseconds, slot(frame - 1).microseconds)
      val expected = smearedAs(plain[frame - 1].picture(), plain[frame].picture(), scale)
      withClue("frame $frame at ${strengths[frame]}") {
        dragged[frame].picture().differenceFrom(expected) shouldBeLessThan AS_LONG
      }
    }
    withClue("a quarter of the strength told from all of it") {
      val full = smearedAs(plain[0].picture(), plain[1].picture(), 1.0)
      dragged[1].picture().differenceFrom(full) shouldBeGreaterThan TOLD_APART
    }
  }

  @Test
  fun framesWithNothingToMeasureFromWaitUpToTheLimitWhilePlaying() {
    waitsWhile(playing = true) shouldContainExactly List(HELD_WITHOUT_REFERENCE) { true } + false
    waitsWhile(playing = false) shouldContainExactly List(HELD_WITHOUT_REFERENCE + 1) { false }
  }

  private fun waitsWhile(playing: Boolean): List<Boolean> {
    val waiting = HiddenFrames().also { it.playing = playing }
    val apart = List(HELD_WITHOUT_REFERENCE + 2) { it * LOST_APART }
    val drawn = apart + (apart.last() + 1)
    val waits = mutableListOf<Boolean>()
    drawn(false, *Array(drawn.size) { 0 to slot(drawn[it]) }, waiting = waiting) { _, frame ->
      if (frame > 1) waits += waiting.waits(slot(drawn[frame - 1]))
    }
    return waits
  }

  private fun ByteArray.picture(): ReadPicture =
    ReadPicture(
      WIDTH,
      HEIGHT,
      ShortArray(WIDTH * HEIGHT * ReadPicture.CHANNELS) { index ->
        val pixel = index / ReadPicture.CHANNELS
        val channel = index % ReadPicture.CHANNELS
        (this[pixel * CHANNELS + channel].toInt() and 0xFF).toShort()
      },
    )

  private fun head(
    shutter: Duration,
    drawsSkipped: Boolean,
    waiting: HiddenFrames? = null,
  ): ShutterHead {
    val written = List(SLOTS, ::slot)
    val handed =
      Media3HandedFrames(
        startUs = 0L,
        writtenUs = written,
        times = written.map { it.microseconds },
        clipStart = Duration.ZERO,
        toleranceUs = slot(1) / 4,
      )
    return ShutterHead(handed, FootageAlpha.Opaque, shutter, drawsSkipped = drawsSkipped, waiting = waiting)
  }

  private fun drawn(
    drawsSkipped: Boolean,
    vararg frames: Pair<Int, Long>,
    waiting: HiddenFrames? = null,
    before: (head: ShutterHead, frame: Int) -> Unit = { _, _ -> },
  ): List<ByteArray> {
    val head = head(FULL_SHUTTER, drawsSkipped, waiting)
    val program = head.toGlShaderProgram(targetContext, false) as BaseGlShaderProgram
    val output = texture(GlUtil.createTexture(WIDTH, HEIGHT, false))
    val framebuffer = GlUtil.createFboForTexture(output)
    try {
      program.configure(WIDTH, HEIGHT)
      return frames.mapIndexed { index, (picture, timeUs) ->
        before(head, index)
        val input = texture(GlUtil.createTexture(picture(picture)))
        GlUtil.focusFramebufferUsingCurrentContext(framebuffer, WIDTH, HEIGHT)
        program.drawFrame(input, timeUs)
        pixels()
      }
    } finally {
      program.release()
      GlUtil.deleteFbo(framebuffer)
    }
  }

  private fun sharp(picture: Int): ByteArray = drawn(false, picture to slot(0)).single()

  private fun slot(index: Int): Long = index * SLOT_US

  private fun texture(id: Int): Int = id.also(textures::add)

  private fun picture(index: Int): Bitmap {
    val random = Random(1)
    val codes =
      IntArray(GRID * GRID) {
        val code = DARKEST + random.nextInt(CONTRAST)
        Color.rgb(code, code, code)
      }
    val knots = Bitmap.createBitmap(codes, GRID, GRID, Bitmap.Config.ARGB_8888)
    val whole = Bitmap.createScaledBitmap(knots, GRID * CELL, GRID * CELL, true)
    return Bitmap.createBitmap(whole, index * TRAVEL, 0, WIDTH, HEIGHT)
  }

  private fun pixels(): ByteArray {
    val buffer = ByteBuffer.allocateDirect(WIDTH * HEIGHT * CHANNELS)
    GLES20.glReadPixels(0, 0, WIDTH, HEIGHT, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
    GlUtil.checkGlError()
    return ByteArray(buffer.capacity()).also(buffer::get)
  }

  private fun differenceOf(
    one: ByteArray,
    other: ByteArray,
  ): Double = one.indices.sumOf { abs((one[it].toInt() and 0xFF) - (other[it].toInt() and 0xFF)) } / one.size.toDouble()

  private companion object {
    const val WIDTH = 384
    const val HEIGHT = 216
    const val SLOTS = 20
    const val LOST_APART = 5
    const val SLOT_US = 33_333L
    const val GRID = 128
    const val CELL = 4
    const val TRAVEL = 12
    const val DARKEST = 80
    const val CONTRAST = 100
    const val CHANNELS = 4
    const val TOLD_APART = 1.0
    const val SAME = 0.1
    const val AS_LONG = 0.6
  }
}
