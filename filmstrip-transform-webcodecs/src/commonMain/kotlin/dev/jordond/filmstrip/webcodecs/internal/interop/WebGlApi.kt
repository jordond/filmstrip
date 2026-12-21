@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal external class OffscreenCanvas(
  width: Int,
  height: Int,
) : JsAny {
  fun getContext(
    contextId: String,
    options: JsAny,
  ): WebGl2?
}

internal external interface WebGl2 : JsAny {
  fun createShader(type: Int): JsAny?

  fun shaderSource(
    shader: JsAny,
    source: String,
  )

  fun compileShader(shader: JsAny)

  fun getShaderParameter(
    shader: JsAny,
    pname: Int,
  ): Boolean

  fun getShaderInfoLog(shader: JsAny): String?

  fun deleteShader(shader: JsAny?)

  fun createProgram(): JsAny?

  fun attachShader(
    program: JsAny,
    shader: JsAny,
  )

  fun linkProgram(program: JsAny)

  fun getProgramParameter(
    program: JsAny,
    pname: Int,
  ): Boolean

  fun getProgramInfoLog(program: JsAny): String?

  fun deleteProgram(program: JsAny?)

  fun useProgram(program: JsAny?)

  fun getAttribLocation(
    program: JsAny,
    name: String,
  ): Int

  fun getUniformLocation(
    program: JsAny,
    name: String,
  ): JsAny?

  fun createBuffer(): JsAny?

  fun bindBuffer(
    target: Int,
    buffer: JsAny?,
  )

  fun bufferData(
    target: Int,
    data: Float32Array,
    usage: Int,
  )

  fun deleteBuffer(buffer: JsAny?)

  fun enableVertexAttribArray(index: Int)

  fun vertexAttribPointer(
    index: Int,
    size: Int,
    type: Int,
    normalized: Boolean,
    stride: Int,
    offset: Int,
  )

  fun createTexture(): JsAny?

  fun activeTexture(texture: Int)

  fun bindTexture(
    target: Int,
    texture: JsAny?,
  )

  fun texParameteri(
    target: Int,
    pname: Int,
    param: Int,
  )

  fun texImage2D(
    target: Int,
    level: Int,
    internalformat: Int,
    format: Int,
    type: Int,
    source: JsAny,
  )

  fun texImage2D(
    target: Int,
    level: Int,
    internalformat: Int,
    width: Int,
    height: Int,
    border: Int,
    format: Int,
    type: Int,
    pixels: JsAny?,
  )

  fun texSubImage2D(
    target: Int,
    level: Int,
    xoffset: Int,
    yoffset: Int,
    width: Int,
    height: Int,
    format: Int,
    type: Int,
    pixels: JsAny,
  )

  fun generateMipmap(target: Int)

  fun deleteTexture(texture: JsAny?)

  fun isTexture(texture: JsAny?): Boolean

  fun createFramebuffer(): JsAny?

  fun bindFramebuffer(
    target: Int,
    framebuffer: JsAny?,
  )

  fun framebufferTexture2D(
    target: Int,
    attachment: Int,
    textarget: Int,
    texture: JsAny?,
    level: Int,
  )

  fun checkFramebufferStatus(target: Int): Int

  fun deleteFramebuffer(framebuffer: JsAny?)

  fun pixelStorei(
    pname: Int,
    param: Int,
  )

  fun viewport(
    x: Int,
    y: Int,
    width: Int,
    height: Int,
  )

  fun scissor(
    x: Int,
    y: Int,
    width: Int,
    height: Int,
  )

  fun clearColor(
    red: Float,
    green: Float,
    blue: Float,
    alpha: Float,
  )

  fun clear(mask: Int)

  fun enable(cap: Int)

  fun disable(cap: Int)

  fun blendFuncSeparate(
    srcRgb: Int,
    dstRgb: Int,
    srcAlpha: Int,
    dstAlpha: Int,
  )

  fun uniformMatrix3fv(
    location: JsAny?,
    transpose: Boolean,
    value: Float32Array,
  )

  fun uniformMatrix4fv(
    location: JsAny?,
    transpose: Boolean,
    value: Float32Array,
  )

  fun uniform1f(
    location: JsAny?,
    x: Float,
  )

  fun uniform1i(
    location: JsAny?,
    x: Int,
  )

  fun uniform1fv(
    location: JsAny?,
    value: Float32Array,
  )

  fun uniform2f(
    location: JsAny?,
    x: Float,
    y: Float,
  )

  fun uniform3f(
    location: JsAny?,
    x: Float,
    y: Float,
    z: Float,
  )

  fun uniform4f(
    location: JsAny?,
    x: Float,
    y: Float,
    z: Float,
    w: Float,
  )

  fun drawArrays(
    mode: Int,
    first: Int,
    count: Int,
  )

  fun readPixels(
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    format: Int,
    type: Int,
    pixels: Uint8Array,
  )

  fun getExtension(name: String): GlExtension?

  fun getParameter(pname: Int): Int
}

internal external interface GlExtension : JsAny {
  fun loseContext()
}
