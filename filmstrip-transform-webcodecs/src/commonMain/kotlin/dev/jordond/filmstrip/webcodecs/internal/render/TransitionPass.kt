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
  val color: ArgbColor,
  val colourIsLater: Boolean,
)

internal fun RenderedClip.transitionMixAt(compositionUs: Double): TransitionMix? {
  val slot = outputSlotOf(compositionUs.microseconds, frameRate)
  val arriving = transitionIn?.takeIf { slot in it.slots }
  val leaving = transitionOut?.takeIf { slot in it.slots }
  val edge = arriving ?: leaving ?: return null
  val partner = edge.partner
  check(partner is TransitionPartner.Colour) { "The browser planner refuses a transition whose partner is a clip." }
  return TransitionMix(
    transitionProgressAt(slot, edge.slots, edge.easing),
    partner.color,
    colourIsLater =
      arriving == null,
  )
}

internal class TransitionPass private constructor(
  private val gl: WebGl2,
  private val program: JsAny,
  private val frames: PassFrames,
  private val colour: JsAny?,
  private val progress: JsAny?,
  private val colourIsLater: JsAny?,
) {
  fun frame(
    width: Int,
    height: Int,
  ): JsAny = frames.read(width, height).framebuffer

  fun mix(
    mix: TransitionMix,
    target: JsAny?,
    width: Int,
    height: Int,
  ) {
    gl.useProgram(program)
    gl.bindFramebuffer(GL_FRAMEBUFFER, target)
    gl.disable(GL_BLEND)
    gl.uniform3f(
      colour,
      mix.color.red / MAX_CODE,
      mix.color.green / MAX_CODE,
      mix.color.blue / MAX_CODE,
    )
    gl.uniform1f(progress, mix.progress.toFloat())
    gl.uniform1f(colourIsLater, if (mix.colourIsLater) 1f else 0f)
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, frames.read(width, height).texture)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.enable(GL_BLEND)
  }

  fun release() {
    frames.release()
    gl.deleteProgram(program)
  }

  companion object {
    fun create(
      gl: WebGl2,
      buffer: JsAny,
    ): TransitionPass {
      val program = linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, MIX_FRAGMENT_SHADER)
      gl.useProgram(program)
      gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
      bindQuad(gl, program)
      gl.uniform1i(gl.getUniformLocation(program, "uFrame"), 0)
      return TransitionPass(
        gl = gl,
        program = program,
        frames = PassFrames(gl, hdr = false, alpha = FrameAlpha.Straight),
        colour = gl.getUniformLocation(program, "uColour"),
        progress = gl.getUniformLocation(program, "uProgress"),
        colourIsLater = gl.getUniformLocation(program, "uColourIsLater"),
      )
    }
  }
}

private const val MAX_CODE = 255f
