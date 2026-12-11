package dev.jordond.filmstrip.media3.internal

import android.opengl.GLES30
import androidx.media3.common.util.GlUtil
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.FootageAlpha
import dev.jordond.filmstrip.transform.internal.MotionFigures
import dev.jordond.filmstrip.transform.internal.ShutterShader
import dev.jordond.filmstrip.transform.internal.motionSizeOf

internal class MotionBlur(
  alpha: FootageAlpha,
) {
  private val lumaPass = ShutterPass(ShutterShader.luma(alpha))
  private val searchPasses = ShutterShader.SEARCHES.map(::ShutterPass)
  private val matchPass = ShutterPass(ShutterShader.MATCH)
  private val keptPass = ShutterPass(ShutterShader.KEPT)
  private val fieldPass = ShutterPass(ShutterShader.FIELD)
  private val blurPass = ShutterPass(ShutterShader.blur(alpha))
  private val copyPass = ShutterPass(COPY_SHADER)
  private val lumas = LinkedHashMap<Int, ShutterTarget>()
  private var bench: MotionBench? = null

  val kept: Set<Int> get() = lumas.keys.toSet()

  fun keep(
    index: Int,
    frame: Int,
    size: Size,
  ) {
    val grid = motionSizeOf(size)
    if (bench?.grid != grid) resize(grid)
    val target =
      lumas.remove(index)
        ?: if (lumas.size < KEPT_LUMAS) ShutterTarget(grid, mipmapped = true) else lumas.remove(lumas.keys.first())
    checkNotNull(target)
    lumas[index] = target
    offScreen {
      lumaPass.draw(target, mapOf("uFrame" to frame)) { program ->
        GLES30.glUniform2f(
          GLES30.glGetUniformLocation(program, "uSize"),
          grid.width.toFloat(),
          grid.height.toFloat(),
        )
      }
      GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
      GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target.texture)
      GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    }
    GlUtil.checkGlError()
  }

  fun copy(frame: Int) {
    copyPass.draw(null, mapOf("uFrame" to frame))
    GlUtil.checkGlError()
  }

  fun draw(
    frame: Int,
    index: Int,
    reference: Int,
    scale: Float,
  ) {
    val standing = checkNotNull(bench)
    val textures =
      mapOf("uBefore" to lumas.getValue(reference).texture, "uAfter" to lumas.getValue(index).texture)
    offScreen {
      var motion: ShutterTarget? = null
      searchPasses.zip(standing.searches).forEach { (pass, target) ->
        pass.draw(target, textures + listOfNotNull(motion?.let { "uMotion" to it.texture }))
        motion = target
      }
      val moved = "uMotion" to checkNotNull(motion).texture
      matchPass.draw(standing.match, textures + moved)
      keptPass.draw(standing.kept, mapOf("uMatch" to standing.match.texture))
      fieldPass.draw(
        standing.field,
        mapOf(moved, "uMatch" to standing.match.texture, "uKept" to standing.kept.texture),
      )
    }
    blurPass.draw(null, mapOf("uFrame" to frame, "uField" to standing.field.texture)) { program ->
      GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uScale"), scale)
    }
    GlUtil.checkGlError()
  }

  fun release() {
    (searchPasses + lumaPass + matchPass + keptPass + fieldPass + blurPass + copyPass).forEach { it.release() }
    releaseTargets()
    GlUtil.checkGlError()
  }

  private fun resize(grid: Size) {
    releaseTargets()
    bench = offScreen { MotionBench(grid) }
  }

  private fun releaseTargets() {
    lumas.values.forEach { it.release() }
    lumas.clear()
    bench?.release()
    bench = null
  }
}

private class MotionBench(
  val grid: Size,
) {
  val searches =
    MotionFigures.SEARCHES.map { ShutterTarget(Size(grid.width shr it.level, grid.height shr it.level)) }
  val match = ShutterTarget(grid)
  val kept = ShutterTarget(Size(1, 1))
  val field = ShutterTarget(grid)

  fun release() {
    (searches + match + kept + field).forEach { it.release() }
  }
}

private class ShutterTarget(
  val size: Size,
  mipmapped: Boolean = false,
) {
  val texture: Int
  val framebuffer: Int

  init {
    val ids = IntArray(1)
    GLES30.glGenTextures(1, ids, 0)
    texture = ids[0]
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
    val shrinks = if (mipmapped) GLES30.GL_LINEAR_MIPMAP_NEAREST else GLES30.GL_NEAREST
    val grows = if (mipmapped) GLES30.GL_LINEAR else GLES30.GL_NEAREST
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, shrinks)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, grows)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    GLES30.glTexImage2D(
      GLES30.GL_TEXTURE_2D,
      0,
      GLES30.GL_RGBA8,
      size.width,
      size.height,
      0,
      GLES30.GL_RGBA,
      GLES30.GL_UNSIGNED_BYTE,
      null,
    )
    if (mipmapped) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    GLES30.glGenFramebuffers(1, ids, 0)
    framebuffer = ids[0]
    offScreen {
      GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
      GLES30.glFramebufferTexture2D(
        GLES30.GL_FRAMEBUFFER,
        GLES30.GL_COLOR_ATTACHMENT0,
        GLES30.GL_TEXTURE_2D,
        texture,
        0,
      )
    }
    GlUtil.checkGlError()
  }

  fun release() {
    GLES30.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
    GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
  }
}

private class ShutterPass(
  fragmentShader: String,
) {
  private val program = GLES30.glCreateProgram()

  init {
    val shaders =
      listOf(
        compiled(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER),
        compiled(GLES30.GL_FRAGMENT_SHADER, fragmentShader),
      )
    shaders.forEach { GLES30.glAttachShader(program, it) }
    GLES30.glLinkProgram(program)
    val linked = IntArray(1)
    GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0)
    if (linked[0] != GLES30.GL_TRUE) {
      throw GlUtil.GlException(
        GLES30.glGetProgramInfoLog(program) + shaders.joinToString { GLES30.glGetShaderInfoLog(it) },
      )
    }
    shaders.forEach(GLES30::glDeleteShader)
  }

  fun draw(
    onto: ShutterTarget?,
    textures: Map<String, Int>,
    uniforms: (Int) -> Unit = {},
  ) {
    GLES30.glUseProgram(program)
    textures.entries.forEachIndexed { unit, (name, texture) ->
      GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
      GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
      GLES30.glUniform1i(GLES30.glGetUniformLocation(program, name), unit)
      if (name == FRAME_SAMPLER) {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
      }
    }
    uniforms(program)
    if (onto != null) {
      GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, onto.framebuffer)
      GLES30.glViewport(0, 0, onto.size.width, onto.size.height)
    }
    GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
  }

  fun release() {
    GLES30.glDeleteProgram(program)
  }

  private fun compiled(
    type: Int,
    code: String,
  ): Int {
    val shader = GLES30.glCreateShader(type)
    GLES30.glShaderSource(shader, code)
    GLES30.glCompileShader(shader)
    return shader
  }
}

private fun <T> offScreen(block: () -> T): T {
  val output = IntArray(1)
  val viewport = IntArray(VIEWPORT_SIZE)
  GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, output, 0)
  GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, viewport, 0)
  try {
    return block()
  } finally {
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, output[0])
    GLES30.glViewport(viewport[0], viewport[1], viewport[2], viewport[3])
  }
}

private const val FRAME_SAMPLER = "uFrame"
private const val QUAD_VERTICES = 4
private const val VIEWPORT_SIZE = 4
private const val KEPT_LUMAS = 8

private val VERTEX_SHADER =
  """
  #version 300 es
  void main() {
    vec2 corner = vec2(gl_VertexID & 1, gl_VertexID >> 1);
    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
  }
  """.trimIndent()

private val COPY_SHADER =
  """
  #version 300 es
  precision highp float;
  uniform sampler2D uFrame;
  out vec4 outColor;
  void main() {
    outColor = texelFetch(uFrame, ivec2(gl_FragCoord.xy), 0);
  }
  """.trimIndent()
