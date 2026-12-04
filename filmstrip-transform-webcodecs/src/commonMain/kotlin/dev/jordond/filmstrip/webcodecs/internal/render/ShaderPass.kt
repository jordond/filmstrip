@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effect.WebGlStep
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportFailure
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import dev.jordond.filmstrip.webcodecs.internal.interop.toFloat32Array
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration

internal class ShaderPass(
  private val gl: WebGl2,
  private val buffer: JsAny,
  private val outputWidth: Int,
  private val outputHeight: Int,
  hdr: Boolean,
  private val tables: StepTables = StepTables(gl),
) {
  private val programs = mutableMapOf<String, LinkedStep>()
  private val pool = StepFramePool(gl, hdr)
  private var straighten: JsAny? = null
  private var premultiply: JsAny? = null

  val tableTextures: List<JsAny> get() = tables.textures

  fun run(
    passes: List<WebGlPass>,
    frames: PassFrames,
    width: Int,
    height: Int,
    compositionTime: Duration,
  ): JsAny {
    if (frames.alpha == FrameAlpha.Premultiplied) convert(straightenProgram(), frames, width, height)
    runStraight(passes, frames, width, height, compositionTime)
    if (frames.alpha == FrameAlpha.Premultiplied) convert(premultiplyProgram(), frames, width, height)
    return frames.read(width, height).texture
  }

  fun runOnto(
    passes: List<WebGlPass>,
    frames: PassFrames,
    target: JsAny?,
    width: Int,
    height: Int,
    compositionTime: Duration,
  ) {
    require(frames.alpha == FrameAlpha.Straight) { "runOnto takes straight color frames" }
    runStraight(passes.dropLast(1), frames, width, height, compositionTime)
    runSteps(passes.last(), frames.read(width, height).texture, target, width, height, compositionTime)
  }

  fun drawPremultiplied(
    frames: PassFrames,
    width: Int,
    height: Int,
    draw: () -> Unit,
  ) {
    require(frames.alpha == FrameAlpha.Straight) { "drawPremultiplied takes straight color frames" }
    convert(premultiplyProgram(), frames, width, height)
    gl.bindFramebuffer(GL_FRAMEBUFFER, frames.read(width, height).framebuffer)
    gl.viewport(0, 0, width, height)
    draw()
    gl.viewport(0, 0, outputWidth, outputHeight)
    convert(straightenProgram(), frames, width, height)
  }

  fun release() {
    programs.values.forEach { gl.deleteProgram(it.program) }
    programs.clear()
    listOfNotNull(straighten, premultiply).forEach { gl.deleteProgram(it) }
    straighten = null
    premultiply = null
    pool.release()
    tables.forget()
  }

  fun forgetTables() {
    tables.forget()
  }

  private fun runStraight(
    passes: List<WebGlPass>,
    frames: PassFrames,
    width: Int,
    height: Int,
    compositionTime: Duration,
  ) {
    passes.forEach { pass ->
      val input = frames.read(width, height).texture
      runSteps(pass, input, frames.write(width, height).framebuffer, width, height, compositionTime)
      frames.swap()
    }
  }

  private fun convert(
    program: JsAny,
    frames: PassFrames,
    width: Int,
    height: Int,
  ) {
    drawConverted(program, frames.read(width, height).texture, frames.write(width, height).framebuffer, width, height)
    frames.swap()
  }

  private fun drawConverted(
    program: JsAny,
    input: JsAny,
    target: JsAny?,
    width: Int,
    height: Int,
  ) {
    gl.useProgram(program)
    gl.bindFramebuffer(GL_FRAMEBUFFER, target)
    gl.viewport(0, 0, width, height)
    gl.disable(GL_BLEND)
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, input)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.enable(GL_BLEND)
    gl.viewport(0, 0, outputWidth, outputHeight)
  }

  private fun straightenProgram(): JsAny = straighten ?: conversionProgram(STRAIGHTEN).also { straighten = it }

  private fun premultiplyProgram(): JsAny = premultiply ?: conversionProgram(PREMULTIPLY).also { premultiply = it }

  private fun conversionProgram(body: String): JsAny {
    val program = linkedProgram(gl, PASS_VERTEX_SHADER, conversionFragment(body))
    gl.useProgram(program)
    gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
    bindQuad(gl, program)
    gl.uniform1i(gl.getUniformLocation(program, "uFrame"), 0)
    return program
  }

  private fun runSteps(
    pass: WebGlPass,
    input: JsAny,
    target: JsAny?,
    width: Int,
    height: Int,
    compositionTime: Duration,
  ) {
    val outputs = mutableMapOf<String, PassFrame>()
    pass.steps.forEachIndexed { index, step ->
      val size = step.targetAt(width, height)
      val frameTables = step.texturesAt(compositionTime, width, height)
      frameTables.keys.forEach { sampler ->
        if (sampler in step.reads || sampler in step.textures) {
          throw BrowserExportFailure("Step ${step.name} of ${pass.programKey} binds $sampler twice.")
        }
      }
      val textures =
        step.reads.mapValues { (_, source) ->
          if (source == WebGlStep.INPUT) input else outputs.getValue(source).texture
        } +
          (step.textures + frameTables).mapValues { (_, table) ->
            tables.textureOf("${pass.programKey}/${step.name}", table)
          }
      val frame = StepFrame(pass, step, textures, width, height, compositionTime)
      if (index < pass.steps.lastIndex) {
        val output = pool.acquire(size.width, size.height)
        outputs[step.name] = output
        draw(frame, output.framebuffer, size.width, size.height)
      } else {
        if (size.width != width || size.height != height) {
          throw BrowserExportFailure(
            "Step ${step.name} of ${pass.programKey} is the last and draws at $size, not the ${width}x$height frame.",
          )
        }
        draw(frame, target, width, height)
      }
    }
    outputs.values.forEach(pool::give)
    tables.evictPastBound()
  }

  private fun draw(
    frame: StepFrame,
    target: JsAny?,
    targetWidth: Int,
    targetHeight: Int,
  ) {
    val linked = linkedFor(frame.pass, frame.step, frame.textures.keys)
    gl.useProgram(linked.program)
    frame.step
      .uniformsAt(frame.compositionTime, frame.width, frame.height)
      .forEach { (name, value) -> upload(linked, frame.pass, name, value) }
    gl.bindFramebuffer(GL_FRAMEBUFFER, target)
    gl.viewport(0, 0, targetWidth, targetHeight)
    gl.disable(GL_BLEND)
    frame.textures.forEach { (sampler, texture) ->
      gl.activeTexture(GL_TEXTURE0 + linked.units.getValue(sampler))
      gl.bindTexture(GL_TEXTURE_2D, texture)
    }
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.activeTexture(GL_TEXTURE0)
    gl.enable(GL_BLEND)
    gl.viewport(0, 0, outputWidth, outputHeight)
  }

  private fun linkedFor(
    pass: WebGlPass,
    step: WebGlStep,
    samplers: Set<String>,
  ): LinkedStep {
    val key = "${pass.programKey}/${step.name}"
    val linked =
      programs.getOrPut(key) {
        val program = linkedProgram(gl, PASS_VERTEX_SHADER, step.fragmentSource)
        gl.useProgram(program)
        gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
        bindQuad(gl, program)
        val units =
          samplers
            .withIndex()
            .associate { (unit, sampler) -> sampler to unit }
        units.forEach { (sampler, unit) -> gl.uniform1i(gl.getUniformLocation(program, sampler), unit) }
        LinkedStep(program, step.fragmentSource, units)
      }
    if (linked.source != step.fragmentSource) {
      throw BrowserExportFailure("Program $key was handed two different fragment sources.")
    }
    return linked
  }

  private fun upload(
    linked: LinkedStep,
    pass: WebGlPass,
    name: String,
    value: FloatArray,
  ) {
    val at = linked.locations.getOrPut(name) { gl.getUniformLocation(linked.program, name) }
    if (name.endsWith(ARRAY_SUFFIX)) {
      gl.uniform1fv(at, value.toFloat32Array())
      return
    }
    when (value.size) {
      1 -> {
        gl.uniform1f(at, value[0])
      }
      2 -> {
        gl.uniform2f(at, value[0], value[1])
      }
      3 -> {
        gl.uniform3f(at, value[0], value[1], value[2])
      }
      4 -> {
        gl.uniform4f(at, value[0], value[1], value[2], value[3])
      }
      MAT3_FLOATS -> {
        gl.uniformMatrix3fv(at, false, value.toFloat32Array())
      }
      MAT4_FLOATS -> {
        gl.uniformMatrix4fv(at, false, value.toFloat32Array())
      }
      else -> {
        throw BrowserExportFailure(
          "Program ${pass.programKey} set uniform $name to ${value.size} floats, which is no GLSL float, vec or mat.",
        )
      }
    }
  }
}

internal enum class FrameAlpha {
  Straight,

  Premultiplied,
}

internal class PassFrames(
  private val gl: WebGl2,
  private val hdr: Boolean,
  val alpha: FrameAlpha,
) {
  private val frames = arrayOfNulls<PassFrame>(2)
  private var reading = 0

  fun read(
    width: Int,
    height: Int,
  ): PassFrame = frameAt(reading, width, height)

  fun write(
    width: Int,
    height: Int,
  ): PassFrame = frameAt(1 - reading, width, height)

  fun swap() {
    reading = 1 - reading
  }

  fun release() {
    frames.forEach { frame ->
      if (frame != null) {
        gl.deleteFramebuffer(frame.framebuffer)
        gl.deleteTexture(frame.texture)
      }
    }
  }

  private fun frameAt(
    index: Int,
    width: Int,
    height: Int,
  ): PassFrame {
    val held = frames[index]
    if (held != null && held.width == width && held.height == height) return held
    val frame =
      if (held == null) {
        val texture = createFramebufferTexture(gl, width, height, hdr)
        PassFrame(texture, createComplete(gl, texture), width, height)
      } else {
        allocate(gl, held.texture, width, height, hdr)
        PassFrame(held.texture, held.framebuffer, width, height)
      }
    frames[index] = frame
    return frame
  }
}

internal class PassFrame(
  val texture: JsAny,
  val framebuffer: JsAny,
  val width: Int,
  val height: Int,
)

private class StepFramePool(
  private val gl: WebGl2,
  private val hdr: Boolean,
) {
  private val idle = mutableListOf<PassFrame>()

  fun acquire(
    width: Int,
    height: Int,
  ): PassFrame {
    val fits = idle.firstOrNull { it.width == width && it.height == height }
    if (fits != null) {
      idle.remove(fits)
      return fits
    }
    val held = idle.removeLastOrNull()
    if (held != null) {
      allocate(gl, held.texture, width, height, hdr)
      return PassFrame(held.texture, held.framebuffer, width, height)
    }
    val texture = createFramebufferTexture(gl, width, height, hdr)
    return PassFrame(texture, createComplete(gl, texture), width, height)
  }

  fun give(frame: PassFrame) {
    idle += frame
  }

  fun release() {
    idle.forEach { frame ->
      gl.deleteFramebuffer(frame.framebuffer)
      gl.deleteTexture(frame.texture)
    }
    idle.clear()
  }
}

private class StepFrame(
  val pass: WebGlPass,
  val step: WebGlStep,
  val textures: Map<String, JsAny>,
  val width: Int,
  val height: Int,
  val compositionTime: Duration,
)

private class LinkedStep(
  val program: JsAny,
  val source: String,
  val units: Map<String, Int>,
) {
  val locations = mutableMapOf<String, JsAny?>()
}

internal val PASS_VERTEX_SHADER =
  """
  #version 300 es
  in vec2 aPosition;
  out vec2 vUv;
  void main() {
    vUv = aPosition * 0.5 + 0.5;
    gl_Position = vec4(aPosition, 0.0, 1.0);
  }
  """.trimIndent()

private fun conversionFragment(body: String): String =
  """
  #version 300 es
  precision highp float;
  uniform sampler2D uFrame;
  out vec4 fragColor;
  void main() {
    vec4 texel = texelFetch(uFrame, ivec2(gl_FragCoord.xy), 0);
    $body
  }
  """.trimIndent()

private const val STRAIGHTEN = "fragColor = vec4(texel.a > 0.0 ? texel.rgb / texel.a : vec3(0.0), texel.a);"
private const val PREMULTIPLY = "fragColor = vec4(texel.rgb * texel.a, texel.a);"
private const val ARRAY_SUFFIX = "[0]"
private const val MAT3_FLOATS = 9
private const val MAT4_FLOATS = 16
