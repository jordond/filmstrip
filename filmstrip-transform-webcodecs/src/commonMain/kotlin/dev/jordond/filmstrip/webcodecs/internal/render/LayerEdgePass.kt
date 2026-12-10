@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal class LayerCut(
  val across: Boolean,
  val extentPx: Int,
  val originPx: Int,
  val spanStartPx: Int,
  val spanLengthPx: Int,
  val shiftPx: Int,
)

internal class LayerEdgePass private constructor(
  private val gl: WebGl2,
  private val program: JsAny,
  private val frames: PassFrames,
  private val uniforms: Map<String, JsAny?>,
) {
  fun mixed(
    earlier: JsAny,
    later: JsAny,
    mix: TransitionMix,
    colour: FloatArray?,
    geometry: EdgeGeometry?,
    rect: PixelRect,
    width: Int,
    height: Int,
  ): JsAny {
    begin(earlier, later, rect, width, height)
    val side =
      when {
        colour == null -> ColourSide.None
        mix.partnerIsLater -> ColourSide.Later
        else -> ColourSide.Earlier
      }
    if (colour != null) gl.uniform3f(uniforms["uColour"], colour[0], colour[1], colour[2])
    gl.uniform1i(uniforms["uColourSide"], side.ordinal)
    gl.uniform1f(uniforms["uProgress"], mix.progress.toFloat())
    if (geometry == null) {
      gl.uniform1i(uniforms["uMode"], MODE_MIX)
    } else {
      gl.uniform1i(uniforms["uMode"], geometry.motion.ordinal + 1)
      gl.uniform1i(uniforms["uAcross"], if (geometry.across) 1 else 0)
      gl.uniform1i(uniforms["uReversed"], if (geometry.reversed) 1 else 0)
      gl.uniform1i(uniforms["uExtent"], geometry.extentPx)
      gl.uniform1i(uniforms["uOrigin"], geometry.originPx)
      gl.uniform1i(uniforms["uPx"], geometry.px)
    }
    return finish(width, height)
  }

  fun cut(
    picture: JsAny,
    cut: LayerCut,
    rect: PixelRect,
    width: Int,
    height: Int,
  ): JsAny {
    begin(picture, picture, rect, width, height)
    gl.uniform1i(uniforms["uMode"], MODE_CUT)
    gl.uniform1i(uniforms["uAcross"], if (cut.across) 1 else 0)
    gl.uniform1i(uniforms["uExtent"], cut.extentPx)
    gl.uniform1i(uniforms["uOrigin"], cut.originPx)
    gl.uniform1i(uniforms["uSpanStart"], cut.spanStartPx)
    gl.uniform1i(uniforms["uSpanLength"], cut.spanLengthPx)
    gl.uniform1i(uniforms["uShift"], cut.shiftPx)
    return finish(width, height)
  }

  private fun begin(
    earlier: JsAny,
    later: JsAny,
    rect: PixelRect,
    width: Int,
    height: Int,
  ) {
    gl.useProgram(program)
    gl.bindFramebuffer(GL_FRAMEBUFFER, frames.read(width, height).framebuffer)
    gl.viewport(0, 0, width, height)
    gl.disable(GL_BLEND)
    gl.uniform4f(
      uniforms["uRect"],
      rect.left.toFloat(),
      (height - rect.bottom).toFloat(),
      rect.right.toFloat(),
      (height - rect.top).toFloat(),
    )
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, earlier)
    gl.activeTexture(GL_TEXTURE1)
    gl.bindTexture(GL_TEXTURE_2D, later)
  }

  private fun finish(
    width: Int,
    height: Int,
  ): JsAny {
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.activeTexture(GL_TEXTURE0)
    gl.enable(GL_BLEND)
    return frames.read(width, height).texture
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
    ): LayerEdgePass {
      val program = linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, LAYER_EDGE_FRAGMENT_SHADER)
      gl.useProgram(program)
      gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
      bindQuad(gl, program)
      gl.uniform1i(gl.getUniformLocation(program, "uFrom"), 0)
      gl.uniform1i(gl.getUniformLocation(program, "uTo"), 1)
      return LayerEdgePass(
        gl,
        program,
        PassFrames(gl, hdr, FrameAlpha.Premultiplied),
        UNIFORMS.associateWith { gl.getUniformLocation(program, it) },
      )
    }
  }
}

private const val MODE_MIX = 0
private const val MODE_CUT = 4

private val UNIFORMS =
  listOf(
    "uColour",
    "uColourSide",
    "uProgress",
    "uMode",
    "uAcross",
    "uReversed",
    "uExtent",
    "uOrigin",
    "uPx",
    "uSpanStart",
    "uSpanLength",
    "uShift",
    "uRect",
  )

private val LAYER_EDGE_FRAGMENT_SHADER =
  """
  #version 300 es
  precision highp float;
  precision highp int;
  uniform sampler2D uFrom;
  uniform sampler2D uTo;
  uniform vec3 uColour;
  uniform int uColourSide;
  uniform float uProgress;
  uniform int uMode;
  uniform int uAcross;
  uniform int uReversed;
  uniform int uExtent;
  uniform int uOrigin;
  uniform int uPx;
  uniform int uSpanStart;
  uniform int uSpanLength;
  uniform int uShift;
  uniform vec4 uRect;
  out vec4 outColor;
  vec4 fetchAlong(sampler2D picture, ivec2 at, int along) {
    return texelFetch(picture, uAcross == 1 ? ivec2(along, at.y) : ivec2(at.x, along), 0);
  }
  int placed(int distance) {
    return (uReversed == 1 ? uExtent - 1 - distance : distance) + uOrigin;
  }
  void main() {
    ivec2 at = ivec2(gl_FragCoord.xy);
    ivec4 rect = ivec4(uRect);
    if (at.x < rect.x || at.y < rect.y || at.x >= rect.z || at.y >= rect.w) {
      outColor = vec4(0.0);
      return;
    }
    vec4 colour = vec4(uColour, 1.0);
    if (uMode == ${MODE_MIX}) {
      vec4 from = uColourSide == ${ColourSide.Earlier.ordinal} ? colour : texelFetch(uFrom, at, 0);
      vec4 to = uColourSide == ${ColourSide.Later.ordinal} ? colour : texelFetch(uTo, at, 0);
      outColor = from + (to - from) * uProgress;
      return;
    }
    int coord = uAcross == 1 ? at.x : at.y;
    int relative = coord - uOrigin;
    if (uMode == ${MODE_CUT}) {
      outColor = relative < uSpanStart || relative >= uSpanStart + uSpanLength
        ? vec4(0.0)
        : fetchAlong(uTo, at, coord - uShift);
      return;
    }
    int distance = uReversed == 1 ? uExtent - 1 - relative : relative;
    vec4 picked;
    if (distance < uPx) {
      int read = uMode == ${EdgeMotion.Wipe.ordinal + 1} ? distance : distance + uExtent - uPx;
      picked = uColourSide == ${ColourSide.Later.ordinal} ? colour : fetchAlong(uTo, at, placed(read));
    } else {
      int read = uMode == ${EdgeMotion.Push.ordinal + 1} ? distance - uPx : distance;
      picked = uColourSide == ${ColourSide.Earlier.ordinal} ? colour : fetchAlong(uFrom, at, placed(read));
    }
    outColor = picked;
  }
  """.trimIndent()
