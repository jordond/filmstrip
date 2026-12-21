@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import dev.jordond.filmstrip.webcodecs.internal.interop.toFloat32Array
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal class UprightPass(
  private val gl: WebGl2,
  private val buffer: JsAny,
  private val program: JsAny,
  private val matrix: JsAny?,
) {
  private val targets = mutableMapOf<Boolean, UprightTarget>()

  fun upright(
    decoded: JsAny,
    stored: Size,
    orientation: PictureOrientation,
    hdr: Boolean,
  ): JsAny {
    val shown = orientation.orientedSize(stored)
    val target = targets.getOrPut(hdr) { UprightTarget.create(gl, shown, hdr) }
    target.resize(gl, shown, hdr)
    gl.useProgram(program)
    gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
    bindQuad(gl, program)
    gl.uniformMatrix3fv(matrix, false, textureMatrixOf(orientation, stored).toFloat32Array())
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, decoded)
    gl.bindFramebuffer(GL_FRAMEBUFFER, target.framebuffer)
    gl.viewport(0, 0, shown.width, shown.height)
    gl.disable(GL_BLEND)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.enable(GL_BLEND)
    return target.texture
  }

  fun release() {
    targets.values.forEach { it.release(gl) }
    gl.deleteProgram(program)
  }

  companion object {
    fun create(
      gl: WebGl2,
      buffer: JsAny,
    ): UprightPass {
      val program = linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, UPRIGHT_FRAGMENT_SHADER)
      gl.useProgram(program)
      gl.uniform1i(gl.getUniformLocation(program, "uFrame"), 0)
      return UprightPass(gl, buffer, program, gl.getUniformLocation(program, "uTextureMatrix"))
    }
  }
}

private class UprightTarget(
  val texture: JsAny,
  val framebuffer: JsAny,
  private var size: Size,
) {
  fun resize(
    gl: WebGl2,
    shown: Size,
    hdr: Boolean,
  ) {
    if (shown == size) return
    allocate(gl, texture, shown.width, shown.height, hdr)
    size = shown
  }

  fun release(gl: WebGl2) {
    gl.deleteFramebuffer(framebuffer)
    gl.deleteTexture(texture)
  }

  companion object {
    fun create(
      gl: WebGl2,
      shown: Size,
      hdr: Boolean,
    ): UprightTarget {
      val texture = createFramebufferTexture(gl, shown.width, shown.height, hdr)
      return UprightTarget(texture, createComplete(gl, texture), shown)
    }
  }
}

internal val UPRIGHT_FRAGMENT_SHADER =
  """
  #version 300 es
  precision highp float;
  uniform sampler2D uFrame;
  uniform mat3 uTextureMatrix;
  in vec2 vTexCoord;
  out vec4 outColor;
  void main() {
    vec3 stored = uTextureMatrix * vec3(vTexCoord.x, 1.0 - vTexCoord.y, 1.0);
    outColor = texture(uFrame, vec2(stored.x, 1.0 - stored.y));
  }
  """.trimIndent()
