package dev.jordond.filmstrip.media3

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.color.hlgSignalFromScene
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.PlatformEffect
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

internal class ReadPicture(
  val width: Int,
  val height: Int,
  private val codes: ShortArray,
  private val light: FloatArray = FloatArray(0),
) {
  fun lightAt(
    pixel: Int,
    channel: Int,
  ): Float = light[pixel * CHANNELS + channel]

  fun codeAt(
    pixel: Int,
    channel: Int,
  ): Int = codes[pixel * CHANNELS + channel].toInt()

  fun differences(other: ReadPicture): PictureDifference {
    check(width == other.width && height == other.height) {
      "pictures of ${width}x$height and ${other.width}x${other.height} cannot be compared"
    }
    var worst = 0
    var differing = 0
    for (pixel in 0 until width * height) {
      var apart = 0
      for (channel in 0 until CHANNELS) {
        apart = max(apart, abs(codes[pixel * CHANNELS + channel] - other.codes[pixel * CHANNELS + channel]))
      }
      worst = max(worst, apart)
      if (apart > 0) differing++
    }
    return PictureDifference(worst, differing.toDouble() / (width * height))
  }

  companion object {
    const val CHANNELS = 3
  }
}

internal class PictureDifference(
  val worst: Int,
  val share: Double,
)

internal class RouteRead(
  val times: List<Long>,
  val pictures: Map<Long, ReadPicture>,
  val glThread: String,
)

internal class RouteReadback(
  private val keepEvery: Int,
  private val keepAtMost: Int,
) {
  private val times = CopyOnWriteArrayList<Long>()
  private val pictures = ConcurrentHashMap<Long, ReadPicture>()
  val lightBelowZero = ConcurrentHashMap<Long, Pair<Int, Float>>()

  @Volatile
  private var glThread = ""

  val spec: EffectSpec = ReadbackSpec

  val resolver: EffectResolver =
    EffectResolver { spec, _, _ ->
      if (spec === ReadbackSpec) EffectResolution.Resolved(PlatformEffect(ReadbackEffect())) else null
    }

  fun clear() {
    times.clear()
    pictures.clear()
    lightBelowZero.clear()
    glThread = ""
  }

  fun read(): RouteRead = RouteRead(times.toList(), pictures.toMap(), glThread)

  private inner class ReadbackEffect : GlEffect {
    override fun toGlShaderProgram(
      context: Context,
      useHdr: Boolean,
    ): GlShaderProgram = ReadbackProgram(useHdr)
  }

  private inner class ReadbackProgram(
    private val hdr: Boolean,
  ) : BaseGlShaderProgram(hdr, 1) {
    private val program =
      GlProgram(VERTEX, FRAGMENT).apply {
        setBufferAttribute(
          "aFramePosition",
          GlUtil.getNormalizedCoordinateBounds(),
          GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
        setInternalTexturesRequireNearestSampling(true)
      }
    private val readFramebuffer = IntArray(1)
    private var width = 0
    private var height = 0
    private var lastBelow = 0 to 0f
    private var lastLight = FloatArray(0)

    override fun configure(
      inputWidth: Int,
      inputHeight: Int,
    ): Size {
      width = inputWidth
      height = inputHeight
      return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(
      inputTexId: Int,
      presentationTimeUs: Long,
    ) {
      glThread = Thread.currentThread().name
      val index = times.size
      times += presentationTimeUs
      if (index % keepEvery == 0 &&
        index / keepEvery < keepAtMost
      ) {
        pictures[presentationTimeUs] = readTexture(inputTexId)
        lightBelowZero[presentationTimeUs] = lastBelow
      }
      program.use()
      program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
      program.bindAttributesAndUniforms()
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
      GlUtil.checkGlError()
    }

    private fun readTexture(texture: Int): ReadPicture {
      val previous = IntArray(1)
      GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, previous, 0)
      if (readFramebuffer[0] == 0) GLES20.glGenFramebuffers(1, readFramebuffer, 0)
      GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, readFramebuffer[0])
      GLES20.glFramebufferTexture2D(
        GLES20.GL_FRAMEBUFFER,
        GLES20.GL_COLOR_ATTACHMENT0,
        GLES20.GL_TEXTURE_2D,
        texture,
        0,
      )
      val codes = if (hdr) tenBitHlgCodes() else eightBitCodes()
      GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, previous[0])
      GlUtil.checkGlError()
      return ReadPicture(width, height, codes, lastLight)
    }

    private fun eightBitCodes(): ShortArray {
      val buffer = ByteBuffer.allocateDirect(width * height * RGBA).order(ByteOrder.nativeOrder())
      GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
      return ShortArray(width * height * ReadPicture.CHANNELS) { at ->
        (buffer.get((at / ReadPicture.CHANNELS) * RGBA + at % ReadPicture.CHANNELS).toInt() and BYTE).toShort()
      }
    }

    private fun tenBitHlgCodes(): ShortArray {
      val buffer = ByteBuffer.allocateDirect(width * height * RGBA * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
      GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_FLOAT, buffer)
      val light = buffer.asFloatBuffer()
      var below = 0
      var lowest = 0f
      for (at in 0 until width * height * RGBA) {
        if (at % RGBA != RGBA - 1 && light.get(at) < 0f) {
          below++
          lowest = minOf(lowest, light.get(at))
        }
      }
      lastBelow = below to lowest
      lastLight =
        FloatArray(width * height * ReadPicture.CHANNELS) { at ->
          light.get((at / ReadPicture.CHANNELS) * RGBA + at % ReadPicture.CHANNELS)
        }
      return ShortArray(width * height * ReadPicture.CHANNELS) { at ->
        val scene = light.get((at / ReadPicture.CHANNELS) * RGBA + at % ReadPicture.CHANNELS).coerceIn(0f, 1f)
        (hlgSignalFromScene(scene) * TEN_BIT_MAX).roundToInt().toShort()
      }
    }

    override fun release() {
      super.release()
      program.delete()
      if (readFramebuffer[0] != 0) GLES20.glDeleteFramebuffers(1, readFramebuffer, 0)
    }
  }

  private object ReadbackSpec : EffectSpec {
    override val id: EffectId get() = EffectId("test.routeReadback")
    override val stage: EffectStage get() = EffectStage.Composite
  }

  private companion object {
    const val RGBA = 4
    const val BYTE = 0xFF
    const val TEN_BIT_MAX = 1023f

    val VERTEX =
      """
      attribute vec4 aFramePosition;
      varying vec2 vTexSamplingCoord;
      void main() {
        gl_Position = aFramePosition;
        vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
      }
      """.trimIndent()

    val FRAGMENT =
      """
      precision highp float;
      uniform sampler2D uTexSampler;
      varying vec2 vTexSamplingCoord;
      void main() {
        gl_FragColor = texture2D(uTexSampler, vTexSamplingCoord);
      }
      """.trimIndent()
  }
}
