@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportFailure
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.OffscreenCanvas
import dev.jordond.filmstrip.webcodecs.internal.interop.toFloat32Array
import kotlin.js.ExperimentalWasmJsInterop

internal fun compositorOf(
  width: Int,
  height: Int,
  fill: Fill,
  hdrTransfer: HdrTransfer?,
): BrowserCompositor {
  val canvas = OffscreenCanvas(width, height)
  val gl =
    canvas.getContext(
      "webgl2",
      JsOptions()
        .put("alpha", true)
        .put("premultipliedAlpha", true)
        .build(),
    ) ?: throw BrowserExportFailure(NO_CONTEXT)

  if (hdrTransfer != null && gl.getExtension(COLOR_BUFFER_FLOAT) == null) {
    throw BrowserExportFailure(NO_FLOAT_BUFFER)
  }

  val program = linkedProgram(gl, COMPOSITE_VERTEX_SHADER, compositeFragmentShader(hdrTransfer))
  gl.useProgram(program)
  gl.uniform1f(gl.getUniformLocation(program, "uOpacity"), 1f)

  val buffer = gl.createBuffer() ?: throw BrowserExportFailure(NO_BUFFER)
  gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
  gl.bufferData(GL_ARRAY_BUFFER, UNIT_QUAD.toFloat32Array(), GL_STATIC_DRAW)
  bindQuad(gl, program)

  val texture = if (hdrTransfer == null) createTexture(gl, GL_LINEAR) else null

  gl.viewport(0, 0, width, height)
  val clearColor = fill.clearColor(hdrTransfer)
  gl.clearColor(clearColor[0], clearColor[1], clearColor[2], 1f)
  gl.enable(GL_BLEND)
  gl.blendOntoFill()

  val hdr = hdrTransfer?.let { buildHdrPass(gl, width, height, it, buffer) }
  val blur =
    if (fill is Fill.Blurred) buildBlurPass(gl, width, height, fill, buffer, hdrTransfer) else null
  gl.useProgram(program)

  val compositor =
    BrowserCompositor(
      canvas = canvas,
      gl = gl,
      width = width,
      height = height,
      program = program,
      buffer = buffer,
      texture = texture,
      texMatrix = gl.getUniformLocation(program, "uTexMatrix"),
      quadScale = gl.getUniformLocation(program, "uQuadScale"),
      quadOffset = gl.getUniformLocation(program, "uQuadOffset"),
      opacity = gl.getUniformLocation(program, "uOpacity"),
      colorMatrix = gl.getUniformLocation(program, "uColorMatrix"),
      compositionColorMatrix = gl.getUniformLocation(program, "uCompositionColorMatrix"),
      canvasUniforms = ClipCanvasUniforms.of(gl, program),
      blur = blur,
      hdr = hdr,
      hdrTransfer = hdrTransfer,
      clearColor = clearColor,
    )
  if (hdrTransfer != null) {
    gl.useProgram(program)
    uploadGradeUniforms(gl, program, hdrTransfer)
  }
  return compositor
}

private fun Fill.clearColor(transfer: HdrTransfer?): FloatArray =
  when (val arm = this) {
    is Fill.Solid -> {
      if (transfer == null) {
        floatArrayOf(
          arm.color.red / MAX_CHANNEL,
          arm.color.green / MAX_CHANNEL,
          arm.color.blue / MAX_CHANNEL,
        )
      } else {
        authoredCompositorLightOf(arm.color)
      }
    }
    is Fill.Blurred -> {
      floatArrayOf(0f, 0f, 0f)
    }
  }

private val UNIT_QUAD = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)

private const val MAX_CHANNEL = 255f

private const val COLOR_BUFFER_FLOAT = "EXT_color_buffer_float"
private const val NO_CONTEXT = "The page gave out no WebGL2 context, so there is nothing to composite on."
private const val NO_BUFFER = "WebGL2 refused to create a vertex buffer."
private const val NO_FLOAT_BUFFER =
  "This context cannot render into a float framebuffer, so an HDR grade has nowhere to " +
    "composite. EXT_color_buffer_float is missing."
