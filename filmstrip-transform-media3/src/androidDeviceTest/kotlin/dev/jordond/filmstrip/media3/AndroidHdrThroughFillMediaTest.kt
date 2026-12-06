package dev.jordond.filmstrip.media3

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLES30
import androidx.media3.common.util.GlUtil
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.nitsFromSignal
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.signalFromTenBitCodes
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.media3Signal
import dev.jordond.filmstrip.effects.media3WorkingLight
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.FullFramePass
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillEdge
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillPass
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import org.junit.Assume.assumeTrue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

class AndroidHdrThroughFillMediaTest {
  private var display = EGL14.EGL_NO_DISPLAY
  private var context = EGL14.EGL_NO_CONTEXT
  private var surface = EGL14.EGL_NO_SURFACE

  @BeforeTest
  fun makeContext() {
    display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    val version = IntArray(2)
    EGL14.eglInitialize(display, version, 0, version, 1)
    val configs = arrayOfNulls<EGLConfig>(1)
    val found = IntArray(1)
    EGL14.eglChooseConfig(display, CONFIG, 0, configs, 0, 1, found, 0)
    context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, CONTEXT, 0)
    surface = EGL14.eglCreatePbufferSurface(display, configs[0], PBUFFER, 0)
    EGL14.eglMakeCurrent(display, surface, surface, context)
    assumeTrue(
      "this device renders to no 32 bit float target",
      GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty().contains("EXT_color_buffer_float"),
    )
  }

  @AfterTest
  fun dropContext() {
    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
    EGL14.eglDestroySurface(display, surface)
    EGL14.eglDestroyContext(display, context)
  }

  @Test
  fun aTransitionInOnAKeptPqGradeMixesFromTheColourInDisplayLight() {
    assertEdgeMixesInLight(HdrTransfer.Pq, IN_EDGE, colourIsLater = false)
  }

  @Test
  fun aTransitionOutOnAKeptPqGradeMixesToTheColourInDisplayLight() {
    assertEdgeMixesInLight(HdrTransfer.Pq, OUT_EDGE, colourIsLater = true)
  }

  @Test
  fun aTransitionInOnAKeptHlgGradeMixesFromTheColourInDisplayLight() {
    assertEdgeMixesInLight(HdrTransfer.Hlg, IN_EDGE, colourIsLater = false)
  }

  @Test
  fun aTransitionOutOnAKeptHlgGradeMixesToTheColourInDisplayLight() {
    assertEdgeMixesInLight(HdrTransfer.Hlg, OUT_EDGE, colourIsLater = true)
  }

  private fun assertEdgeMixesInLight(
    transfer: HdrTransfer,
    slots: LongRange,
    colourIsLater: Boolean,
  ) {
    val pass =
      ThroughFillPass(
        listOf(ThroughFillEdge(slots, Easing.Linear, COLOUR, colourIsLater, TransitionKind.Dissolve)),
        RATE,
        transfer,
      )
    val colour = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(COLOUR)))
    val from = if (colourIsLater) PICTURE else colour
    val to = if (colourIsLater) colour else PICTURE

    listOf(slots.first + slots.count() / 2 - 1, slots.first + slots.count() / 5).forEach { slot ->
      val progress = transitionProgressAt(slot, slots, Easing.Linear)
      val light = dissolvedHdrCodes(from, to, progress, transfer)
      val codes = IntArray(CHANNELS_READ) { dissolvedCode(from[it], to[it], progress) }
      withClue("$transfer slot $slot at $progress: the light mix $light and the code mix $codes are too close") {
        distance(light.toList(), codes.toList()) shouldBeGreaterThan 2 * PATCH_NOISE
      }
      val read = drawn(pass, transfer, slot)
      withClue("$transfer slot $slot at $progress read $read against the light mix ${light.toList()}") {
        distance(read, light.toList()) shouldBeLessThanOrEqual PATCH_NOISE
      }
    }

    val pure = PURE_SLOT
    val read = drawn(pass, transfer, pure)
    withClue("$transfer slot $pure outside the window read $read against the picture ${PICTURE.toList()}") {
      distance(read, PICTURE.toList()) shouldBeLessThanOrEqual PATCH_NOISE
    }
  }

  private fun drawn(
    pass: ThroughFillPass,
    transfer: HdrTransfer,
    slot: Long,
  ): List<Int> {
    val working =
      media3WorkingLight(
        transfer.nitsFromSignal(signalFromTenBitCodes(PICTURE[0], PICTURE[1], PICTURE[2])),
        transfer,
      )
    val input = sourceTexture(working)
    val target = IntArray(1)
    val framebuffer = IntArray(1)
    GLES20.glGenTextures(1, target, 0)
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, target[0])
    allocateFloatTarget()
    GLES20.glGenFramebuffers(1, framebuffer, 0)
    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer[0])
    GLES20.glFramebufferTexture2D(
      GLES20.GL_FRAMEBUFFER,
      GLES20.GL_COLOR_ATTACHMENT0,
      GLES20.GL_TEXTURE_2D,
      target[0],
      0,
    )
    GLES20.glViewport(0, 0, SIDE, SIDE)

    val program =
      pass.toGlShaderProgram(InstrumentationRegistry.getInstrumentation().targetContext, useHdr = true) as FullFramePass
    program.drawFrame(input, outputSlotTime(slot, RATE).inWholeMicroseconds)

    val bytes = ByteBuffer.allocateDirect(CHANNELS * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
    GLES20.glReadPixels(SIDE / 2, SIDE / 2, 1, 1, GLES20.GL_RGBA, GLES20.GL_FLOAT, bytes)
    GlUtil.checkGlError()
    val texel = FloatArray(CHANNELS).also { bytes.asFloatBuffer().get(it) }

    program.release()
    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    GLES20.glDeleteFramebuffers(1, framebuffer, 0)
    GLES20.glDeleteTextures(2, intArrayOf(target[0], input), 0)
    return tenBitCodesFromSignal(media3Signal(texel.copyOf(CHANNELS_READ), transfer)).toList()
  }

  private fun sourceTexture(working: FloatArray): Int {
    val texels = ByteBuffer.allocateDirect(SIDE * SIDE * CHANNELS * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
    repeat(SIDE * SIDE) { floatArrayOf(working[0], working[1], working[2], 1f).forEach(texels::putFloat) }
    texels.rewind()
    val texture = IntArray(1)
    GLES20.glGenTextures(1, texture, 0)
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0])
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexImage2D(
      GLES20.GL_TEXTURE_2D,
      0,
      GLES30.GL_RGBA16F,
      SIDE,
      SIDE,
      0,
      GLES20.GL_RGBA,
      GLES20.GL_FLOAT,
      texels,
    )
    return texture[0]
  }

  private fun allocateFloatTarget() {
    GLES20.glTexImage2D(
      GLES20.GL_TEXTURE_2D,
      0,
      GLES30.GL_RGBA32F,
      SIDE,
      SIDE,
      0,
      GLES20.GL_RGBA,
      GLES20.GL_FLOAT,
      null,
    )
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, 0)
  }

  private fun distance(
    read: List<Int>,
    expected: List<Int>,
  ): Int = read.indices.maxOf { abs(read[it] - expected[it]) }

  private companion object {
    val RATE = FrameRate.of(25)
    val IN_EDGE = 0L..9L
    val OUT_EDGE = 20L..29L
    const val PURE_SLOT = 15L
    val COLOUR = ArgbColor(0xFF2060C0.toInt())
    val PICTURE = intArrayOf(620, 490, 540)
    const val SIDE = 16
    const val CHANNELS = 4
    const val CHANNELS_READ = 3

    val CONFIG =
      intArrayOf(
        EGL14.EGL_RENDERABLE_TYPE,
        0x40,
        EGL14.EGL_SURFACE_TYPE,
        EGL14.EGL_PBUFFER_BIT,
        EGL14.EGL_NONE,
      )
    val CONTEXT = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
    val PBUFFER = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
  }
}
