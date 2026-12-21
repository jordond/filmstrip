@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.FootageAlpha
import dev.jordond.filmstrip.transform.internal.MotionFigures
import dev.jordond.filmstrip.transform.internal.ShutterShader
import dev.jordond.filmstrip.transform.internal.motionSizeOf
import dev.jordond.filmstrip.transform.internal.shutterScale
import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import dev.jordond.filmstrip.webcodecs.internal.time
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration

internal class ShutterPass(
  private val gl: WebGl2,
  private val buffer: JsAny,
) {
  private val programs = mutableMapOf<String, JsAny>()
  private val kept = ArrayDeque<KeptLuma>()
  private val benches = mutableMapOf<Size, MotionBench>()
  private var target: ShutterTarget? = null

  fun keeps(
    source: MediaSource,
    frame: VideoSample,
  ): Boolean {
    val index = kept.indexOfFirst { it.isOf(source, frame) }
    if (index < 0) return false
    kept.addLast(kept.removeAt(index))
    return true
  }

  fun keep(
    clip: RenderedClip,
    frame: VideoSample,
    picture: JsAny,
    size: Size,
  ) {
    val grid = motionSizeOf(size)
    val spent =
      if (kept.size < KEPT_LUMAS) null else kept.removeFirst().takeIf { it.target.size == grid || it.discard() }
    val luma = spent?.target ?: ShutterTarget.create(gl, grid, mipmapped = true)
    val program = programOf(ShutterShader.luma(clip.alpha))
    gl.useProgram(program)
    gl.uniform2f(gl.getUniformLocation(program, "uSize"), grid.width.toFloat(), grid.height.toFloat())
    draw(program, luma, mapOf("uFrame" to picture))
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, luma.texture)
    gl.generateMipmap(GL_TEXTURE_2D)
    kept.addLast(KeptLuma(clip.source, frame.microsecondTimestamp, luma))
  }

  fun blurred(
    clip: RenderedClip,
    picture: JsAny,
    size: Size,
    frame: VideoSample,
    reference: VideoSample,
    shutter: Duration,
  ): JsAny {
    val field = field(lumaOf(clip.source, reference), lumaOf(clip.source, frame))
    val program = programOf(ShutterShader.blur(clip.alpha))
    val scale = shutterScale(shutter, frame.time, reference.time)
    gl.useProgram(program)
    gl.uniform1f(gl.getUniformLocation(program, "uScale"), scale.toFloat())
    val out = target?.takeIf { it.size == size } ?: freshTarget(size)
    draw(program, out, mapOf("uFrame" to picture, "uField" to field.texture))
    return out.texture
  }

  fun forget() {
    kept.forEach { it.target.release(gl) }
    kept.clear()
  }

  fun release() {
    forget()
    benches.values.forEach { it.release(gl) }
    target?.release(gl)
    programs.values.forEach { gl.deleteProgram(it) }
  }

  private fun KeptLuma.discard(): Boolean {
    target.release(gl)
    return false
  }

  private fun freshTarget(size: Size): ShutterTarget {
    target?.release(gl)
    return ShutterTarget.create(gl, size).also { target = it }
  }

  private fun lumaOf(
    source: MediaSource,
    frame: VideoSample,
  ): ShutterTarget = kept.last { it.isOf(source, frame) }.target

  private fun field(
    before: ShutterTarget,
    after: ShutterTarget,
  ): ShutterTarget {
    val bench = benches.getOrPut(after.size) { MotionBench.create(gl, after.size) }
    val lumas = mapOf("uBefore" to before.texture, "uAfter" to after.texture)
    var motion: ShutterTarget? = null
    ShutterShader.SEARCHES.forEachIndexed { index, shader ->
      val found = bench.searches[index]
      draw(programOf(shader), found, lumas + listOfNotNull(motion?.let { "uMotion" to it.texture }))
      motion = found
    }
    val moved = "uMotion" to checkNotNull(motion).texture
    draw(programOf(ShutterShader.MATCH), bench.match, lumas + moved)
    draw(programOf(ShutterShader.KEPT), bench.kept, mapOf("uMatch" to bench.match.texture))
    val graded = mapOf(moved, "uMatch" to bench.match.texture, "uKept" to bench.kept.texture)
    draw(programOf(ShutterShader.FIELD), bench.field, graded)
    return bench.field
  }

  private fun programOf(shader: String): JsAny =
    programs.getOrPut(shader) { linkedProgram(gl, FULLSCREEN_VERTEX_SHADER, shader) }

  private fun draw(
    program: JsAny,
    onto: ShutterTarget,
    textures: Map<String, JsAny>,
  ) {
    gl.useProgram(program)
    gl.bindBuffer(GL_ARRAY_BUFFER, buffer)
    bindQuad(gl, program)
    textures.entries.forEachIndexed { unit, (name, texture) ->
      gl.activeTexture(GL_TEXTURE0 + unit)
      gl.bindTexture(GL_TEXTURE_2D, texture)
      gl.uniform1i(gl.getUniformLocation(program, name), unit)
    }
    gl.bindFramebuffer(GL_FRAMEBUFFER, onto.framebuffer)
    gl.viewport(0, 0, onto.size.width, onto.size.height)
    gl.disable(GL_BLEND)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.enable(GL_BLEND)
  }
}

private class KeptLuma(
  private val source: MediaSource,
  private val timestampUs: Double,
  val target: ShutterTarget,
) {
  fun isOf(
    source: MediaSource,
    frame: VideoSample,
  ): Boolean = this.source === source && timestampUs == frame.microsecondTimestamp
}

private class MotionBench(
  val searches: List<ShutterTarget>,
  val match: ShutterTarget,
  val kept: ShutterTarget,
  val field: ShutterTarget,
) {
  fun release(gl: WebGl2) {
    (searches + match + kept + field).forEach { it.release(gl) }
  }

  companion object {
    fun create(
      gl: WebGl2,
      grid: Size,
    ): MotionBench =
      MotionBench(
        searches =
          MotionFigures.SEARCHES.map {
            ShutterTarget.create(gl, Size(grid.width shr it.level, grid.height shr it.level))
          },
        match = ShutterTarget.create(gl, grid),
        kept = ShutterTarget.create(gl, Size(1, 1)),
        field = ShutterTarget.create(gl, grid),
      )
  }
}

private class ShutterTarget(
  val texture: JsAny,
  val framebuffer: JsAny,
  val size: Size,
) {
  fun release(gl: WebGl2) {
    gl.deleteFramebuffer(framebuffer)
    gl.deleteTexture(texture)
  }

  companion object {
    fun create(
      gl: WebGl2,
      size: Size,
      mipmapped: Boolean = false,
    ): ShutterTarget {
      gl.activeTexture(GL_TEXTURE0)
      val texture = createFramebufferTexture(gl, size.width, size.height, hdr = false)
      if (mipmapped) {
        gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_NEAREST)
        gl.generateMipmap(GL_TEXTURE_2D)
      }
      return ShutterTarget(texture, createComplete(gl, texture), size)
    }
  }
}

private val RenderedClip.alpha: FootageAlpha get() = if (hasAlpha) FootageAlpha.Straight else FootageAlpha.Opaque

private const val KEPT_LUMAS = 8
