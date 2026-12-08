@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.webcodecs.internal.ClipLevel
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import dev.jordond.filmstrip.webcodecs.internal.interop.toFloat32Array
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration

internal const val MAX_LEVELS: Int = 8

internal class ClipLevelUniforms private constructor(
  private val matrices: List<JsAny?>,
  private val boxes: List<JsAny?>,
  private val outsides: List<JsAny?>,
  private val count: JsAny?,
  private val cornersTested: JsAny?,
) {
  fun upload(
    gl: WebGl2,
    levels: List<ClipLevel>,
    corners: Boolean,
  ) {
    gl.uniform1i(count, levels.size)
    gl.uniform1i(cornersTested, if (corners) 1 else 0)
    levels.forEachIndexed { index, level ->
      val (left, bottom, right, top) = level.box
      gl.uniform4f(boxes[index], left, bottom, right, top)
      val (red, green, blue, alpha) = level.outside
      gl.uniform4f(outsides[index], red, green, blue, alpha)
    }
    uploadAt(gl, levels, Duration.ZERO, moving = false)
  }

  fun uploadAt(
    gl: WebGl2,
    levels: List<ClipLevel>,
    compositionTime: Duration,
    moving: Boolean = true,
  ) {
    levels.forEachIndexed { index, level ->
      if (level.matrix.varies != moving) return@forEachIndexed
      gl.uniformMatrix3fv(matrices[index], false, level.matrix.at(compositionTime).toFloat32Array())
    }
  }

  companion object {
    fun of(
      gl: WebGl2,
      program: JsAny,
    ): ClipLevelUniforms =
      ClipLevelUniforms(
        matrices = (0 until MAX_LEVELS).map { gl.getUniformLocation(program, "uLevelMatrix[$it]") },
        boxes = (0 until MAX_LEVELS).map { gl.getUniformLocation(program, "uLevelBox[$it]") },
        outsides = (0 until MAX_LEVELS).map { gl.getUniformLocation(program, "uOutside[$it]") },
        count = gl.getUniformLocation(program, "uLevelCount"),
        cornersTested = gl.getUniformLocation(program, "uCornersTested"),
      )
  }
}
