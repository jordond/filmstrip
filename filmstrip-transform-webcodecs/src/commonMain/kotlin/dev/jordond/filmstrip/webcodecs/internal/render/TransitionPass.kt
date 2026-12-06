@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration.Companion.microseconds

internal class TransitionMix(
  val progress: Double,
  val color: ArgbColor?,
  val partnerIsLater: Boolean,
)

internal fun RenderedClip.transitionMixAt(compositionUs: Double): TransitionMix? {
  val slot = outputSlotOf(compositionUs.microseconds, frameRate)
  val arriving = transitionIn?.takeIf { slot in it.slots }
  val leaving = transitionOut?.takeIf { slot in it.slots }
  val edge = arriving ?: leaving ?: return null
  return TransitionMix(
    transitionProgressAt(slot, edge.slots, edge.easing),
    (edge.partner as? TransitionPartner.Colour)?.color,
    partnerIsLater = arriving == null,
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

  fun frame(
    width: Int,
    height: Int,
  ): JsAny = frames.read(width, height).framebuffer

  fun secondFrame(
    width: Int,
    height: Int,
  ): JsAny = frames.write(width, height).framebuffer

  fun mixSides(
    progress: Double,
    target: JsAny?,
    width: Int,
    height: Int,
  ) {
    val program = sides ?: SidesProgram.create(gl).also { sides = it }
    gl.useProgram(program.program)
    gl.bindFramebuffer(GL_FRAMEBUFFER, target)
    gl.disable(GL_BLEND)
    gl.uniform1f(program.progress, progress.toFloat())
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

  fun release() {
    frames.release()
    sides?.release(gl)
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
