@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal class ToneMapPass(
  private val outputWidth: Int,
  private val outputHeight: Int,
  private val buffer: JsAny,
  private val planes: TenBitPlanes,
  private val target: JsAny,
  private val targetFbo: JsAny,
) {
  private val programs = mutableMapOf<HdrTransfer, JsAny>()
  private var targetWidth = outputWidth
  private var targetHeight = outputHeight

  suspend fun toneMap(
    gl: WebGl2,
    frame: VideoSample,
    transfer: HdrTransfer,
    composite: JsAny,
  ): JsAny {
    val width = frame.codedWidth
    val height = frame.codedHeight
    if (width != targetWidth || height != targetHeight) {
      gl.activeTexture(GL_TEXTURE0)
      allocate(gl, target, width, height, hdr = false)
      targetWidth = width
      targetHeight = height
    }
    planes.upload(gl, frame)
    gl.useProgram(programs.getOrPut(transfer) { planeProgram(gl, toneMapShader(transfer), buffer) })
    gl.bindFramebuffer(GL_FRAMEBUFFER, targetFbo)
    gl.viewport(0, 0, width, height)
    gl.disable(GL_BLEND)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.enable(GL_BLEND)
    gl.viewport(0, 0, outputWidth, outputHeight)
    gl.activeTexture(GL_TEXTURE0)
    gl.useProgram(composite)
    return target
  }

  fun release(gl: WebGl2) {
    planes.release(gl)
    programs.values.forEach { gl.deleteProgram(it) }
    gl.deleteFramebuffer(targetFbo)
    gl.deleteTexture(target)
  }
}

internal fun buildToneMapPass(
  gl: WebGl2,
  width: Int,
  height: Int,
  buffer: JsAny,
): ToneMapPass {
  val target = createFramebufferTexture(gl, width, height, hdr = false)
  val pass =
    ToneMapPass(
      outputWidth = width,
      outputHeight = height,
      buffer = buffer,
      planes = createTenBitPlanes(gl),
      target = target,
      targetFbo = createComplete(gl, target),
    )
  gl.bindFramebuffer(GL_FRAMEBUFFER, null)
  return pass
}
