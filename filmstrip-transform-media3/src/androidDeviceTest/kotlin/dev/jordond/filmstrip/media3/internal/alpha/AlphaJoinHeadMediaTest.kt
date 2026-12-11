package dev.jordond.filmstrip.media3.internal.alpha

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.GLES20
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.test.WebmAlphaClips
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.ByteBuffer
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

@UnstableApi
@OptIn(ExperimentalEncodingApi::class)
class AlphaJoinHeadMediaTest {
  private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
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
    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
    GlUtil.destroyEglContext(display, context)
  }

  @Test
  fun theHeadWritesTheRampPlaneAtTheChosenTimeAsTheFramesAlphaTopAndBottom() {
    val file =
      File(targetContext.cacheDir, "join-ramp9.webm").apply { writeBytes(Base64.decode(WebmAlphaClips.RAMP_VP9)) }
    val head =
      AlphaJoinHead({ it }) { opened ->
        AlphaPlanes(
          DefaultDataSource.Factory(opened),
          Uri.fromFile(file),
          WebmAlphaSamples(CodecKind.Vp9),
          "join-ramp9.webm",
        )
      }

    for (frame in listOf(0, 7, 22, 3)) {
      val read = alphaOf(head, frame * FRAME_US)

      withClue("frame $frame top") { read.top shouldBe WebmAlphaClips.alphaAt(frame) }
      withClue("frame $frame bottom") { read.bottom shouldBe WebmAlphaClips.bottomAlphaAt(frame) }
    }
  }

  @Test
  fun theRowsOfAPlaneAreNotFlippedAndTheColourPassesThrough() {
    val plane =
      AlphaPlane(
        WIDTH,
        HEIGHT,
        0,
        ByteArray(WIDTH * HEIGHT) { if (it / WIDTH < HEIGHT / 2) TOP_CODE.toByte() else BOTTOM_CODE.toByte() },
      )
    val head =
      AlphaJoinHead({ it }) {
        object : AlphaPlaneSource {
          override fun planeAt(sourceTimeUs: Long): AlphaPlane = plane

          override fun close() = Unit
        }
      }

    val read = alphaOf(head, 0)

    withClue("top") { read.top shouldBe TOP_CODE }
    withClue("bottom") { read.bottom shouldBe BOTTOM_CODE }
    withClue("red") { read.red shouldBe RED }
  }

  private class Read(
    val top: Int,
    val bottom: Int,
    val red: Int,
  )

  private fun alphaOf(
    head: AlphaJoinHead,
    compositionUs: Long,
  ): Read {
    val program = head.toGlShaderProgram(targetContext, false) as AlphaJoinProgram
    val input =
      Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(RED, 40, 40)) }
    val inputTexture = GlUtil.createTexture(input)
    val outputTexture = GlUtil.createTexture(WIDTH, HEIGHT, false)
    val framebuffer = GlUtil.createFboForTexture(outputTexture)
    try {
      program.configure(WIDTH, HEIGHT)
      GlUtil.focusFramebufferUsingCurrentContext(framebuffer, WIDTH, HEIGHT)
      program.drawFrame(inputTexture, compositionUs)
      val topPixel = pixel(SAMPLE_COLUMN, HEIGHT - 1 - TOP_ROW)
      val bottomPixel = pixel(SAMPLE_COLUMN, HEIGHT - 1 - BOTTOM_ROW)
      return Read(topPixel[ALPHA], bottomPixel[ALPHA], topPixel[0])
    } finally {
      program.release()
      GlUtil.deleteFbo(framebuffer)
      GlUtil.deleteTexture(outputTexture)
      GlUtil.deleteTexture(inputTexture)
      input.recycle()
    }
  }

  private fun pixel(
    x: Int,
    y: Int,
  ): IntArray {
    val buffer = ByteBuffer.allocateDirect(4)
    GLES20.glReadPixels(x, y, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
    GlUtil.checkGlError()
    return IntArray(4) { buffer.get(it).toInt() and 0xFF }
  }

  private companion object {
    const val WIDTH = WebmAlphaClips.RAMP_WIDTH
    const val HEIGHT = WebmAlphaClips.RAMP_HEIGHT
    const val FRAME_US = 100_000L
    const val TOP_ROW = 5
    const val BOTTOM_ROW = 40
    const val SAMPLE_COLUMN = 10
    const val RED = 200
    const val ALPHA = 3
    const val TOP_CODE = 200
    const val BOTTOM_CODE = 50
  }
}
