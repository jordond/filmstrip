@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration.Companion.microseconds

internal class TransitionMix(
  val kind: TransitionKind,
  val progress: Double,
  val color: ArgbColor?,
  val partnerIsLater: Boolean,
  val beneath: Boolean = false,
)

internal enum class EdgeMotion { Wipe, Slide, Push }

internal enum class ColourSide { None, Earlier, Later }

internal class EdgeGeometry(
  val motion: EdgeMotion,
  val across: Boolean,
  val reversed: Boolean,
  val extentPx: Int,
  val px: Int,
  val originPx: Int = 0,
)

@OptIn(ExperimentalFilmstripApi::class)
internal fun edgeGeometryOf(
  kind: TransitionKind,
  progress: Double,
  width: Int,
  height: Int,
  originX: Int = 0,
  originY: Int = 0,
): EdgeGeometry? {
  val (motion, from) =
    when (kind) {
      TransitionKind.Dissolve, is TransitionKind.FadeThrough -> return null
      is TransitionKind.Wipe -> EdgeMotion.Wipe to kind.from
      is TransitionKind.Slide -> EdgeMotion.Slide to kind.from
      is TransitionKind.Push -> EdgeMotion.Push to kind.from
      else -> error("No edge motion for transition kind $kind.")
    }
  val across = from == TransitionEdge.Start || from == TransitionEdge.End
  val extentPx = if (across) width else height
  val px = if (motion == EdgeMotion.Wipe) wipeEdgePx(progress, extentPx) else slideOffsetPx(progress, extentPx)
  val reversed = from == TransitionEdge.End || from == TransitionEdge.Top
  return EdgeGeometry(motion, across, reversed, extentPx, px, if (across) originX else originY)
}

internal fun RenderedClip.transitionMixAt(compositionUs: Double): TransitionMix? {
  val slot = outputSlotOf(compositionUs.microseconds, frameRate)
  val arriving = transitionIn?.takeIf { slot in it.slots }
  val leaving = transitionOut?.takeIf { slot in it.slots }
  val edge = arriving ?: leaving ?: return null
  return TransitionMix(
    edge.kind,
    transitionProgressAt(slot, edge.slots, edge.easing),
    (edge.partner as? TransitionPartner.Colour)?.color,
    partnerIsLater = arriving == null,
    beneath = edge.partner is TransitionPartner.Beneath,
  )
}

internal fun transitionColourOf(
  color: ArgbColor,
  hdr: Boolean,
): FloatArray =
  if (hdr) {
    authoredCompositorLightOf(color)
  } else {
    floatArrayOf(color.red / MAX_CODE, color.green / MAX_CODE, color.blue / MAX_CODE)
  }

internal class TransitionPass private constructor(
  private val gl: WebGl2,
  private val program: JsAny,
  private val hdr: Boolean,
  private val frames: PassFrames,
  private val colour: JsAny?,
  private val progress: JsAny?,
  private val colourIsLater: JsAny?,
) {
  private var sides: SidesProgram? = null
  private var edges: EdgeProgram? = null

  fun frame(
    width: Int,
    height: Int,
  ): JsAny = frames.read(width, height).framebuffer

  fun secondFrame(
    width: Int,
    height: Int,
  ): JsAny = frames.write(width, height).framebuffer

  fun mixSides(
    mix: TransitionMix,
    target: JsAny?,
    width: Int,
    height: Int,
  ) {
    val geometry = edgeGeometryOf(mix.kind, mix.progress, width, height)
    if (geometry != null) {
      val earlier = frames.read(width, height).texture
      drawEdge(geometry, ColourSide.None, null, earlier, frames.write(width, height).texture, target)
      return
    }
    val program = sides ?: SidesProgram.create(gl).also { sides = it }
    gl.useProgram(program.program)
    gl.bindFramebuffer(GL_FRAMEBUFFER, target)
    gl.disable(GL_BLEND)
    gl.uniform1f(program.progress, mix.progress.toFloat())
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, frames.read(width, height).texture)
    gl.activeTexture(GL_TEXTURE1)
    gl.bindTexture(GL_TEXTURE_2D, frames.write(width, height).texture)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.activeTexture(GL_TEXTURE0)
    gl.enable(GL_BLEND)
  }

  fun mix(
    mix: TransitionMix,
    target: JsAny?,
    width: Int,
    height: Int,
  ) {
    val color = checkNotNull(mix.color) { "A mix with a clip is drawn from two sides." }
    val geometry = edgeGeometryOf(mix.kind, mix.progress, width, height)
    if (geometry != null) {
      val side = if (mix.partnerIsLater) ColourSide.Later else ColourSide.Earlier
      val clip = frames.read(width, height).texture
      drawEdge(geometry, side, transitionColourOf(color, hdr), clip, clip, target)
      return
    }
    gl.useProgram(program)
    gl.bindFramebuffer(GL_FRAMEBUFFER, target)
    gl.disable(GL_BLEND)
    val value = transitionColourOf(color, hdr)
    gl.uniform3f(colour, value[0], value[1], value[2])
    gl.uniform1f(progress, mix.progress.toFloat())
    gl.uniform1f(colourIsLater, if (mix.partnerIsLater) 1f else 0f)
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, frames.read(width, height).texture)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.enable(GL_BLEND)
  }

  private fun drawEdge(
    geometry: EdgeGeometry,
    colourSide: ColourSide,
    colour: FloatArray?,
    earlier: JsAny,
    later: JsAny,
    target: JsAny?,
  ) {
    val program = edges ?: EdgeProgram.create(gl).also { edges = it }
    gl.useProgram(program.program)
    gl.bindFramebuffer(GL_FRAMEBUFFER, target)
    gl.disable(GL_BLEND)
    program.upload(gl, geometry, colourSide, colour)
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, earlier)
    gl.activeTexture(GL_TEXTURE1)
    gl.bindTexture(GL_TEXTURE_2D, later)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.activeTexture(GL_TEXTURE0)
    gl.enable(GL_BLEND)
  }

  fun release() {
    frames.release()
    sides?.release(gl)
    edges?.release(gl)
    gl.deleteProgram(program)
  }

  companion object {
    fun create(
      gl: WebGl2,
      buffer: JsAny,
      hdr: Boolean,
    ): TransitionPass {
      val program = linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, MIX_FRAGMENT_SHADER)
      gl.useProgram(program)
      gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
      bindQuad(gl, program)
      gl.uniform1i(gl.getUniformLocation(program, "uFrame"), 0)
      return TransitionPass(
        gl = gl,
        program = program,
        hdr = hdr,
        frames = PassFrames(gl, hdr = hdr, alpha = FrameAlpha.Straight),
        colour = gl.getUniformLocation(program, "uColour"),
        progress = gl.getUniformLocation(program, "uProgress"),
        colourIsLater = gl.getUniformLocation(program, "uColourIsLater"),
      )
    }
  }
}

private const val MAX_CODE = 255f

private class SidesProgram(
  val program: JsAny,
  val progress: JsAny?,
) {
  fun release(gl: WebGl2) {
    gl.deleteProgram(program)
  }

  companion object {
    fun create(gl: WebGl2): SidesProgram {
      val program = linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, MIX_SIDES_FRAGMENT_SHADER)
      gl.useProgram(program)
      gl.uniform1i(gl.getUniformLocation(program, "uFrom"), 0)
      gl.uniform1i(gl.getUniformLocation(program, "uTo"), 1)
      return SidesProgram(program, gl.getUniformLocation(program, "uProgress"))
    }
  }
}

private class EdgeProgram(
  val program: JsAny,
  private val colour: JsAny?,
  private val colourSide: JsAny?,
  private val motion: JsAny?,
  private val across: JsAny?,
  private val reversed: JsAny?,
  private val extent: JsAny?,
  private val px: JsAny?,
) {
  fun upload(
    gl: WebGl2,
    geometry: EdgeGeometry,
    side: ColourSide,
    value: FloatArray?,
  ) {
    if (value != null) gl.uniform3f(colour, value[0], value[1], value[2])
    gl.uniform1i(colourSide, side.ordinal)
    gl.uniform1i(motion, geometry.motion.ordinal)
    gl.uniform1i(across, if (geometry.across) 1 else 0)
    gl.uniform1i(reversed, if (geometry.reversed) 1 else 0)
    gl.uniform1i(extent, geometry.extentPx)
    gl.uniform1i(px, geometry.px)
  }

  fun release(gl: WebGl2) {
    gl.deleteProgram(program)
  }

  companion object {
    fun create(gl: WebGl2): EdgeProgram {
      val program = linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, EDGE_FRAGMENT_SHADER)
      gl.useProgram(program)
      gl.uniform1i(gl.getUniformLocation(program, "uFrom"), 0)
      gl.uniform1i(gl.getUniformLocation(program, "uTo"), 1)
      return EdgeProgram(
        program = program,
        colour = gl.getUniformLocation(program, "uColour"),
        colourSide = gl.getUniformLocation(program, "uColourSide"),
        motion = gl.getUniformLocation(program, "uMotion"),
        across = gl.getUniformLocation(program, "uAcross"),
        reversed = gl.getUniformLocation(program, "uReversed"),
        extent = gl.getUniformLocation(program, "uExtent"),
        px = gl.getUniformLocation(program, "uPx"),
      )
    }
  }
}

private val MIX_SIDES_FRAGMENT_SHADER =
  """
  #version 300 es
  precision highp float;
  uniform sampler2D uFrom;
  uniform sampler2D uTo;
  uniform float uProgress;
  in vec2 vTexCoord;
  out vec4 outColor;
  void main() {
    vec3 from = texture(uFrom, vTexCoord).rgb;
    vec3 to = texture(uTo, vTexCoord).rgb;
    outColor = vec4(from + (to - from) * uProgress, 1.0);
  }
  """.trimIndent()
