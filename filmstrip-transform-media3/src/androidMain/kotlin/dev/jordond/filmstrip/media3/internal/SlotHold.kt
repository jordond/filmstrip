package dev.jordond.filmstrip.media3.internal

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import kotlin.math.abs

internal class HeldFrame {
  var texture: Int = NO_TEXTURE
  var framebuffer: Int = NO_TEXTURE
  var width: Int = 0
  var height: Int = 0
  var isWritten: Boolean = false
  private var context: EGLContext? = null

  val isFilled: Boolean get() = texture != NO_TEXTURE && context == EGL14.eglGetCurrentContext()

  fun ensure(
    width: Int,
    height: Int,
    useHdr: Boolean,
  ) {
    if (isFilled && this.width == width && this.height == height) return
    release()
    texture = GlUtil.createTexture(width, height, useHdr)
    framebuffer = GlUtil.createFboForTexture(texture)
    context = EGL14.eglGetCurrentContext()
    isWritten = false
    this.width = width
    this.height = height
  }

  fun release() {
    if (isFilled) {
      GlUtil.deleteFbo(framebuffer)
      GlUtil.deleteTexture(texture)
    }
    texture = NO_TEXTURE
    framebuffer = NO_TEXTURE
    context = null
    isWritten = false
  }
}

internal class SlotHold(
  val startUs: Long,
  val firstsUs: List<Long>,
  val toleranceUs: Long,
  val held: HeldFrame,
  val handsOn: Boolean,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = SlotHoldProgram(this, useHdr)

  override fun equals(other: Any?): Boolean =
    other is SlotHold &&
      startUs == other.startUs &&
      firstsUs == other.firstsUs &&
      toleranceUs == other.toleranceUs &&
      held === other.held &&
      handsOn == other.handsOn

  override fun hashCode(): Int = (31 * startUs.hashCode() + firstsUs.hashCode()) * 31 + System.identityHashCode(held)

  override fun toString(): String = "SlotHold(startUs=$startUs, firsts=${firstsUs.size}, handsOn=$handsOn)"
}

internal class SlotHoldProgram(
  private val hold: SlotHold,
  private val useHdr: Boolean,
) : BaseGlShaderProgram(useHdr, 1) {
  private val firsts = hold.firstsUs.sorted().toLongArray()
  private val glProgram =
    try {
      GlProgram(FRAME_VERTEX_SHADER, COPY_FRAGMENT_SHADER)
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }

  init {
    glProgram.setBufferAttribute(
      "aFramePosition",
      GlUtil.getNormalizedCoordinateBounds(),
      GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
    )
    glProgram.setInternalTexturesRequireNearestSampling(true)
  }

  override fun configure(
    inputWidth: Int,
    inputHeight: Int,
  ): Size {
    val held = hold.held
    if (firsts.isEmpty() && held.isFilled && held.isWritten) return Size(held.width, held.height)
    held.ensure(inputWidth, inputHeight, useHdr)
    return Size(inputWidth, inputHeight)
  }

  override fun drawFrame(
    inputTexId: Int,
    presentationTimeUs: Long,
  ) {
    val held = hold.held
    try {
      val starts = startsRun(presentationTimeUs - hold.startUs)
      if (starts) {
        val output = IntArray(1)
        val viewport = IntArray(VIEWPORT_SIZE)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, output, 0)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewport, 0)
        GlUtil.focusFramebufferUsingCurrentContext(held.framebuffer, held.width, held.height)
        copy(inputTexId)
        held.isWritten = true
        GlUtil.focusFramebufferUsingCurrentContext(output[0], viewport[2], viewport[3])
      }
      copy(if (starts || !held.isWritten) inputTexId else held.texture)
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e, presentationTimeUs)
    }
  }

  override fun release() {
    super.release()
    try {
      glProgram.delete()
      if (!hold.handsOn) hold.held.release()
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
  }

  private fun copy(texture: Int) {
    glProgram.use()
    glProgram.setSamplerTexIdUniform("uTexSampler", texture, 0)
    glProgram.bindAttributesAndUniforms()
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
  }

  private fun startsRun(intoUs: Long): Boolean {
    if (firsts.isEmpty()) return false
    val found = firsts.binarySearch(intoUs)
    if (found >= 0) return true
    val after = -found - 1
    return listOf(after - 1, after).any { it in firsts.indices && abs(firsts[it] - intoUs) <= hold.toleranceUs }
  }
}

private const val NO_TEXTURE = -1

private const val VIEWPORT_SIZE = 4

private val COPY_FRAGMENT_SHADER =
  """
  #version 100
  precision highp float;
  uniform sampler2D uTexSampler;
  varying vec2 vTexSamplingCoord;
  void main() {
    gl_FragColor = texture2D(uTexSampler, vTexSamplingCoord);
  }
  """.trimIndent()
