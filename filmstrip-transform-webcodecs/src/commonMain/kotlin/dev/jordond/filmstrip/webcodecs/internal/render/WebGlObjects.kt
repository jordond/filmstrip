@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.webcodecs.internal.BrowserExportFailure
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal fun linkedProgram(
  gl: WebGl2,
  vertexSource: String,
  fragmentSource: String,
): JsAny {
  val vertex = compiledShader(gl, GL_VERTEX_SHADER, vertexSource)
  val fragment = compiledShader(gl, GL_FRAGMENT_SHADER, fragmentSource)
  val program = gl.createProgram() ?: throw BrowserExportFailure(NO_PROGRAM)
  gl.attachShader(program, vertex)
  gl.attachShader(program, fragment)
  gl.linkProgram(program)
  gl.deleteShader(vertex)
  gl.deleteShader(fragment)
  if (!gl.getProgramParameter(program, GL_LINK_STATUS)) {
    throw BrowserExportFailure("The compositor's program did not link: ${gl.getProgramInfoLog(program)}")
  }
  return program
}

private fun compiledShader(
  gl: WebGl2,
  type: Int,
  source: String,
): JsAny {
  val shader = gl.createShader(type) ?: throw BrowserExportFailure(NO_SHADER)
  gl.shaderSource(shader, source)
  gl.compileShader(shader)
  if (!gl.getShaderParameter(shader, GL_COMPILE_STATUS)) {
    throw BrowserExportFailure("The compositor's shader did not compile: ${gl.getShaderInfoLog(shader)}")
  }
  return shader
}

internal fun WebGl2.blendOntoFill() {
  blendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
}

internal fun createFramebufferTexture(
  gl: WebGl2,
  width: Int,
  height: Int,
  hdr: Boolean,
): JsAny = createTexture(gl, GL_LINEAR).also { allocate(gl, it, width, height, hdr) }

internal fun createTexture(
  gl: WebGl2,
  filter: Int,
): JsAny {
  val texture = gl.createTexture() ?: throw BrowserExportFailure(NO_TEXTURE)
  gl.bindTexture(GL_TEXTURE_2D, texture)
  gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter)
  gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter)
  gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
  gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
  return texture
}

internal fun allocate(
  gl: WebGl2,
  texture: JsAny,
  width: Int,
  height: Int,
  hdr: Boolean,
) {
  gl.bindTexture(GL_TEXTURE_2D, texture)
  if (hdr) {
    gl.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, width, height, 0, GL_RGBA, GL_HALF_FLOAT, null)
  } else {
    gl.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
  }
}

internal fun createComplete(
  gl: WebGl2,
  colorTexture: JsAny,
): JsAny {
  val framebuffer = gl.createFramebuffer() ?: throw BrowserExportFailure(NO_FRAMEBUFFER)
  gl.bindFramebuffer(GL_FRAMEBUFFER, framebuffer)
  gl.framebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, colorTexture, 0)
  if (gl.checkFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
    throw BrowserExportFailure(NO_FRAMEBUFFER)
  }
  return framebuffer
}

internal fun bindQuad(
  gl: WebGl2,
  program: JsAny,
) {
  val position = gl.getAttribLocation(program, "aPosition")
  gl.enableVertexAttribArray(position)
  gl.vertexAttribPointer(position, 2, GL_FLOAT, false, 0, 0)
}

private const val NO_TEXTURE = "WebGL2 refused to create a texture."
private const val NO_FRAMEBUFFER = "WebGL2 refused to give a render pass a complete framebuffer."

private const val NO_PROGRAM = "WebGL2 refused to create a program."
private const val NO_SHADER = "WebGL2 refused to create a shader."
