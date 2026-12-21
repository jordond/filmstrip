package dev.jordond.filmstrip.media3.internal

import android.opengl.EGL14
import android.opengl.GLES30
import androidx.media3.common.util.GlUtil
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.FootageAlpha
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeInRange
import java.nio.ByteBuffer
import kotlin.test.Test

class MotionBlurMediaTest {
  @Test
  fun aStandingFrameKeepsItsColourAndItsAlpha() {
    val display = GlUtil.getDefaultEglDisplay()
    val context =
      GlUtil.createEglContext(EGL14.EGL_NO_CONTEXT, display, 3, GlUtil.EGL_CONFIG_ATTRIBUTES_RGBA_8888)
    GlUtil.createFocusedPlaceholderEglSurface(context, display)
    try {
      FootageAlpha.entries.forEach { alpha ->
        val blur = MotionBlur(alpha)
        val frame = GlUtil.createTexture(SIZE.width, SIZE.height, false)
        val output = GlUtil.createTexture(SIZE.width, SIZE.height, false)
        val target = GlUtil.createFboForTexture(output)
        GlUtil.focusFramebufferUsingCurrentContext(GlUtil.createFboForTexture(frame), SIZE.width, SIZE.height)
        GLES30.glClearColor(0.25f, 0.5f, 0.25f, 0.5f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        GlUtil.focusFramebufferUsingCurrentContext(target, SIZE.width, SIZE.height)
        blur.keep(0, frame, SIZE)
        blur.keep(1, frame, SIZE)
        blur.draw(frame, 1, 0, 0.5f)

        val codes = ByteBuffer.allocateDirect(4)
        GLES30.glReadPixels(SIZE.width / 2, SIZE.height / 2, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, codes)
        val expected = listOf(64, 128, 64, if (alpha == FootageAlpha.Opaque) 255 else 128)
        expected.forEachIndexed { channel, code ->
          withClue("$alpha channel $channel") {
            (codes.get(channel).toInt() and 0xFF) shouldBeInRange code - 1..code + 1
          }
        }
        blur.release()
      }
    } finally {
      GlUtil.destroyEglContext(display, context)
    }
  }

  private companion object {
    val SIZE = Size(320, 180)
  }
}
