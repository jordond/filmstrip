package dev.jordond.filmstrip.media3

import android.opengl.EGL14
import android.opengl.GLES20
import android.util.Half
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.LaneMixDrawer
import androidx.media3.effect.LayerMixDrawer
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.route.GPU_FP16_TARGET_FLOOR
import dev.jordond.filmstrip.media3.internal.route.LaneDraw
import dev.jordond.filmstrip.media3.internal.route.LaneDrawMode
import dev.jordond.filmstrip.media3.internal.route.LayerDraw
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test

class AndroidFp16FloorMediaTest {
  @Test
  fun aShownLaneKeepsEveryHalfFloatBelowTheFloor() =
    onFloatTarget { input, read ->
      LaneMixDrawer(true).draw(input, input, LaneDraw(LaneDrawMode.Show, transfer = HdrTransfer.Hlg), SIDE, SIDE)

      read() shouldBe DARK.toList()
    }

  @Test
  fun aLayerOutsideItsScissorKeepsEveryHalfFloatBelowTheFloor() =
    onFloatTarget { input, read ->
      val draw = LayerDraw(sequence = 0, scissor = PixelRect(0, 0, SIDE / 2, SIDE), opacity = 1f)
      LayerMixDrawer(true).draw(input, input, draw, SIDE, SIDE, 0, HdrTransfer.Hlg)

      val read = read()
      for (row in 0 until SIDE) {
        for (column in SIDE / 2 until SIDE) {
          val at = (row * SIDE + column) * CHANNELS
          withClue("column $column row $row") { read[at] shouldBe DARK[at] }
        }
      }
    }

  @Test
  fun aKeptHlgDissolveWritesNothingBetweenZeroAndTheFloor() =
    onFloatTarget { input, read ->
      val draw = LaneDraw(LaneDrawMode.Dissolve, progress = 0.5, transfer = HdrTransfer.Hlg)
      LaneMixDrawer(true).draw(input, input, draw, SIDE, SIDE)

      read().forEachIndexed { at, value ->
        withClue("value $at reads $value") { (value == 0f || value >= GPU_FP16_TARGET_FLOOR) shouldBe true }
      }
    }

  @Test
  fun aKeptHlgLayerMixWritesNothingBetweenZeroAndTheFloor() =
    onFloatTarget { input, read ->
      val draw = LayerDraw(sequence = 0, scissor = PixelRect(0, 0, SIDE, SIDE), opacity = 0.5f)
      LayerMixDrawer(true).draw(input, input, draw, SIDE, SIDE, 0, HdrTransfer.Hlg)

      read().forEachIndexed { at, value ->
        withClue("value $at reads $value") { (value == 0f || value >= GPU_FP16_TARGET_FLOOR) shouldBe true }
      }
    }

  private fun onFloatTarget(body: (input: Int, read: () -> List<Float>) -> Unit) {
    val display = GlUtil.getDefaultEglDisplay()
    val context =
      GlUtil.createEglContext(
        EGL14.EGL_NO_CONTEXT,
        display,
        OPEN_GL_ES_3,
        GlUtil.EGL_CONFIG_ATTRIBUTES_RGBA_1010102,
      )
    val surface = GlUtil.createFocusedPlaceholderEglSurface(context, display)
    try {
      val input = GlUtil.createTexture(SIDE, SIDE, true)
      val data = ByteBuffer.allocateDirect(DARK.size * Short.SIZE_BYTES).order(ByteOrder.nativeOrder())
      DARK.forEach { data.putShort(Half.toHalf(it)) }
      data.rewind()
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
      GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, SIDE, SIDE, GLES20.GL_RGBA, GL_HALF_FLOAT, data)
      val output = GlUtil.createTexture(SIDE, SIDE, true)
      val framebuffer = IntArray(1)
      GLES20.glGenFramebuffers(1, framebuffer, 0)
      GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer[0])
      GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, output, 0)
      GLES20.glViewport(0, 0, SIDE, SIDE)
      body(input) {
        val buffer = ByteBuffer.allocateDirect(SIDE * SIDE * CHANNELS * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, SIDE, SIDE, GLES20.GL_RGBA, GLES20.GL_FLOAT, buffer)
        buffer.asFloatBuffer().let { floats -> List(SIDE * SIDE * CHANNELS) { floats.get(it) } }
      }
    } finally {
      GlUtil.destroyEglSurface(display, surface)
      GlUtil.destroyEglContext(display, context)
    }
  }

  private companion object {
    const val SIDE = 16
    const val CHANNELS = 4
    const val OPEN_GL_ES_3 = 3
    const val GL_HALF_FLOAT = 0x140B
    val DARK =
      List(SIDE * SIDE * CHANNELS) { at ->
        if (at % CHANNELS ==
          CHANNELS - 1
        ) {
          1f
        } else {
          Half.toFloat(Half.toHalf((at / CHANNELS + 1) * 8e-7f))
        }
      }
  }
}
