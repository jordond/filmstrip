@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.webcodecs.internal.interop.ArrayBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.Uint16Array
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import dev.jordond.filmstrip.webcodecs.internal.interop.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.get

internal class TenBitPlanes(
  private val textures: List<JsAny>,
) {
  private var planes: ArrayBuffer? = null

  fun bufferFor(size: Int): ArrayBuffer {
    planes?.takeIf { it.byteLength >= size }?.let { return it }
    return ArrayBuffer(size).also { planes = it }
  }

  suspend fun upload(
    gl: WebGl2,
    frame: VideoSample,
  ) {
    val options = EMPTY_OPTIONS
    val frameWidth = frame.codedWidth
    val frameHeight = frame.codedHeight
    val bytes = bufferFor(frame.allocationSize(options))
    val layout = frame.copyTo(bytes, options).await()

    gl.pixelStorei(GL_UNPACK_FLIP_Y_WEBGL, 0)
    gl.pixelStorei(GL_UNPACK_ALIGNMENT, SAMPLE_BYTES)
    for (index in 0 until PLANES) {
      val plane = checkNotNull(layout[index]) { "a ten-bit frame reports three planes" }
      val samplesPerRow = plane.stride / SAMPLE_BYTES
      val planeWidth = if (index == 0) frameWidth else (frameWidth + 1) / 2
      val planeHeight = if (index == 0) frameHeight else (frameHeight + 1) / 2
      gl.activeTexture(GL_TEXTURE0 + index)
      gl.bindTexture(GL_TEXTURE_2D, textures[index])
      gl.pixelStorei(GL_UNPACK_ROW_LENGTH, samplesPerRow)
      gl.texImage2D(
        GL_TEXTURE_2D,
        0,
        GL_R16UI,
        planeWidth,
        planeHeight,
        0,
        GL_RED_INTEGER,
        GL_UNSIGNED_SHORT,
        Uint16Array(bytes, plane.offset, samplesPerRow * planeHeight),
      )
    }
    gl.pixelStorei(GL_UNPACK_ROW_LENGTH, 0)
    gl.pixelStorei(GL_UNPACK_ALIGNMENT, DEFAULT_ALIGNMENT)
  }

  fun release(gl: WebGl2) {
    textures.forEach { gl.deleteTexture(it) }
  }
}

internal fun createTenBitPlanes(gl: WebGl2): TenBitPlanes = TenBitPlanes(List(PLANES) { createTexture(gl, GL_NEAREST) })

internal fun planeProgram(
  gl: WebGl2,
  fragmentSource: String,
  buffer: JsAny,
): JsAny {
  val program = linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, fragmentSource)
  gl.useProgram(program)
  gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
  bindQuad(gl, program)
  listOf("uY", "uU", "uV").forEachIndexed { index, name ->
    gl.uniform1i(gl.getUniformLocation(program, name), index)
  }
  return program
}

internal const val PLANES: Int = 3
internal const val SAMPLE_BYTES: Int = 2
private const val DEFAULT_ALIGNMENT = 4

private val EMPTY_OPTIONS: JsAny = JsOptions().build()
