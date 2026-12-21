@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration

internal class UnderFillStage private constructor(
  private val gl: WebGl2,
  private val program: JsAny,
  private val opacity: JsAny?,
  private val frames: PassFrames,
) {
  fun open(
    width: Int,
    height: Int,
    clearColor: FloatArray,
  ) {
    gl.bindFramebuffer(GL_FRAMEBUFFER, frames.read(width, height).framebuffer)
    gl.clearColor(0f, 0f, 0f, 0f)
    gl.clear(GL_COLOR_BUFFER_BIT)
    gl.clearColor(clearColor[0], clearColor[1], clearColor[2], 1f)
  }

  fun frame(
    width: Int,
    height: Int,
  ): JsAny = frames.read(width, height).framebuffer

  fun picture(
    width: Int,
    height: Int,
  ): JsAny = frames.read(width, height).texture

  fun run(
    shaderPass: ShaderPass,
    passes: List<WebGlPass>,
    width: Int,
    height: Int,
    compositionTime: Duration,
  ): JsAny = shaderPass.run(passes, frames, width, height, compositionTime)

  fun lay(
    picture: JsAny,
    weight: Float = 1f,
  ) {
    gl.useProgram(program)
    gl.uniform1f(opacity, weight)
    gl.blendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, picture)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.blendOntoFill()
  }

  fun release() {
    frames.release()
    gl.deleteProgram(program)
  }

  companion object {
    fun create(
      gl: WebGl2,
      buffer: JsAny,
      hdr: Boolean,
    ): UnderFillStage {
      val program = linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, LAY_FRAGMENT_SHADER)
      gl.useProgram(program)
      gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
      bindQuad(gl, program)
      gl.uniform1i(gl.getUniformLocation(program, "uPicture"), 0)
      val opacity = gl.getUniformLocation(program, "uOpacity")
      return UnderFillStage(gl, program, opacity, PassFrames(gl, hdr, FrameAlpha.Premultiplied))
    }
  }
}

private val LAY_FRAGMENT_SHADER =
  """
  #version 300 es
  precision highp float;
  uniform sampler2D uPicture;
  uniform float uOpacity;
  in vec2 vTexCoord;
  out vec4 outColor;
  void main() {
    vec4 texel = texture(uPicture, vTexCoord);
    outColor = texel.a > 0.0 ? texel * uOpacity : vec4(0.0);
  }
  """.trimIndent()
