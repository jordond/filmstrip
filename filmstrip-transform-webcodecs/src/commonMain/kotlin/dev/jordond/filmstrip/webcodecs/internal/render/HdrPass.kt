@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.Uint8Array
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import dev.jordond.filmstrip.webcodecs.internal.interop.jsArrayOf
import dev.jordond.filmstrip.webcodecs.internal.interop.toByteArray
import dev.jordond.filmstrip.webcodecs.internal.opacity
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsArray

internal class HdrPass(
  val outputWidth: Int,
  val outputHeight: Int,
  val planes: TenBitPlanes,
  val unpackProgram: JsAny,
  val linearTexture: JsAny,
  val linearFbo: JsAny,
  var linearWidth: Int,
  var linearHeight: Int,
  val outputTexture: JsAny,
  val outputFbo: JsAny,
  val packProgram: JsAny,
  val packTexture: JsAny,
  val packFbo: JsAny,
  val packed: Uint8Array,
  val presentProgram: JsAny,
  val layout: JsArray<JsAny>,
  val colorSpace: JsAny,
) {
  fun resize(
    gl: WebGl2,
    width: Int,
    height: Int,
  ) {
    if (width == linearWidth && height == linearHeight) return
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, linearTexture)
    gl.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, width, height, 0, GL_RGBA, GL_HALF_FLOAT, null)
    linearWidth = width
    linearHeight = height
  }

  suspend fun unpack(
    gl: WebGl2,
    frame: VideoSample,
    composite: JsAny,
  ): JsAny {
    resize(gl, frame.codedWidth, frame.codedHeight)
    planes.upload(gl, frame)
    gl.useProgram(unpackProgram)
    gl.bindFramebuffer(GL_FRAMEBUFFER, linearFbo)
    gl.viewport(0, 0, frame.codedWidth, frame.codedHeight)
    gl.disable(GL_BLEND)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.enable(GL_BLEND)
    gl.viewport(0, 0, outputWidth, outputHeight)
    gl.activeTexture(GL_TEXTURE0)
    gl.useProgram(composite)
    return linearTexture
  }

  fun solid(
    gl: WebGl2,
    solid: MediaSource.Solid,
    composite: JsAny,
    clearColor: FloatArray,
  ): JsAny {
    val light = authoredCompositorLightOf(solid.color)
    resize(gl, 1, 1)
    gl.bindFramebuffer(GL_FRAMEBUFFER, linearFbo)
    gl.viewport(0, 0, 1, 1)
    gl.clearColor(light[0], light[1], light[2], solid.opacity)
    gl.clear(GL_COLOR_BUFFER_BIT)
    gl.clearColor(clearColor[0], clearColor[1], clearColor[2], 1f)
    gl.viewport(0, 0, outputWidth, outputHeight)
    gl.activeTexture(GL_TEXTURE0)
    gl.useProgram(composite)
    return linearTexture
  }

  fun pack(
    gl: WebGl2,
    composite: JsAny,
  ): Uint8Array {
    gl.useProgram(packProgram)
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, outputTexture)
    gl.bindFramebuffer(GL_FRAMEBUFFER, packFbo)
    gl.viewport(0, 0, outputWidth / 2, 2 * outputHeight)
    gl.disable(GL_BLEND)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.readPixels(0, 0, outputWidth / 2, 2 * outputHeight, GL_RGBA, GL_UNSIGNED_BYTE, packed)
    gl.enable(GL_BLEND)
    gl.viewport(0, 0, outputWidth, outputHeight)
    gl.useProgram(composite)
    return packed
  }

  fun codes(
    gl: WebGl2,
    composite: JsAny,
  ): ShortArray = interleavedTenBitCodes(pack(gl, composite).toByteArray(), outputWidth, outputHeight)

  fun present(
    gl: WebGl2,
    composite: JsAny,
  ) {
    gl.useProgram(presentProgram)
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, outputTexture)
    gl.bindFramebuffer(GL_FRAMEBUFFER, null)
    gl.disable(GL_BLEND)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.enable(GL_BLEND)
    gl.useProgram(composite)
  }

  fun release(gl: WebGl2) {
    planes.release(gl)
    gl.deleteProgram(unpackProgram)
    gl.deleteFramebuffer(linearFbo)
    gl.deleteTexture(linearTexture)
    gl.deleteFramebuffer(outputFbo)
    gl.deleteTexture(outputTexture)
    gl.deleteProgram(packProgram)
    gl.deleteFramebuffer(packFbo)
    gl.deleteTexture(packTexture)
    gl.deleteProgram(presentProgram)
  }
}

internal fun buildHdrPass(
  gl: WebGl2,
  width: Int,
  height: Int,
  transfer: HdrTransfer,
  buffer: JsAny,
): HdrPass {
  val unpackProgram = planeProgram(gl, unpackShader(transfer), buffer)

  val linearTexture = createTexture(gl, GL_LINEAR)
  allocate(gl, linearTexture, width, height, hdr = true)
  val linearFbo = createComplete(gl, linearTexture)

  val outputTexture = createTexture(gl, GL_LINEAR)
  allocate(gl, outputTexture, width, height, hdr = true)
  val outputFbo = createComplete(gl, outputTexture)

  val packProgram = linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, packShader(transfer))
  gl.useProgram(packProgram)
  gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
  bindQuad(gl, packProgram)
  gl.uniform1i(gl.getUniformLocation(packProgram, "uTexSampler"), 0)
  gl.uniform2f(gl.getUniformLocation(packProgram, "uSize"), width.toFloat(), height.toFloat())
  val packTexture = createTexture(gl, GL_NEAREST)
  allocate(gl, packTexture, width / 2, 2 * height, hdr = false)
  val packFbo = createComplete(gl, packTexture)

  val presentProgram = linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, PRESENT_FRAGMENT_SHADER)
  gl.useProgram(presentProgram)
  gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
  bindQuad(gl, presentProgram)
  gl.uniform1i(gl.getUniformLocation(presentProgram, "uTexSampler"), 0)

  gl.bindFramebuffer(GL_FRAMEBUFFER, null)

  val planes = PackPlanes(width, height)
  return HdrPass(
    outputWidth = width,
    outputHeight = height,
    planes = createTenBitPlanes(gl),
    unpackProgram = unpackProgram,
    linearTexture = linearTexture,
    linearFbo = linearFbo,
    linearWidth = width,
    linearHeight = height,
    outputTexture = outputTexture,
    outputFbo = outputFbo,
    packProgram = packProgram,
    packTexture = packTexture,
    packFbo = packFbo,
    packed = Uint8Array(planes.stride * 2 * height),
    presentProgram = presentProgram,
    layout =
      jsArrayOf(
        listOf(
          planeLayout(0, planes.stride),
          planeLayout(planes.cb, planes.stride),
          planeLayout(planes.cr, planes.stride),
        ),
      ),
    colorSpace =
      JsOptions()
        .put("primaries", "bt2020")
        .put("transfer", if (transfer == HdrTransfer.Pq) "pq" else "hlg")
        .put("matrix", "bt2020-ncl")
        .put("fullRange", false)
        .build(),
  )
}

private class PackPlanes(
  width: Int,
  height: Int,
) {
  val stride = width * SAMPLE_BYTES
  val cb = stride * height
  val cr = cb + stride * (height / 2)
}

private fun planeLayout(
  offset: Int,
  stride: Int,
): JsAny =
  JsOptions()
    .put("offset", offset)
    .put("stride", stride)
    .build()

internal fun interleavedTenBitCodes(
  packed: ByteArray,
  width: Int,
  height: Int,
): ShortArray {
  val planes = PackPlanes(width, height)
  val codes = ShortArray(width * height * CODES_PER_PIXEL)
  for (y in 0 until height) {
    for (x in 0 until width) {
      val at = (y * width + x) * CODES_PER_PIXEL
      val chroma = (y / 2) * planes.stride + (x / 2) * SAMPLE_BYTES
      codes[at] = packed.codeAt(y * planes.stride + x * SAMPLE_BYTES)
      codes[at + 1] = packed.codeAt(planes.cb + chroma)
      codes[at + 2] = packed.codeAt(planes.cr + chroma)
    }
  }
  return codes
}

private fun ByteArray.codeAt(offset: Int): Short =
  ((this[offset].toInt() and BYTE_MASK) or ((this[offset + 1].toInt() and BYTE_MASK) shl Byte.SIZE_BITS)).toShort()

private const val CODES_PER_PIXEL = 3
private const val BYTE_MASK = 0xFF
