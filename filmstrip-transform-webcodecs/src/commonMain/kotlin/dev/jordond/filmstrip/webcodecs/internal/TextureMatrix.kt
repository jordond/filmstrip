package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.effect.WebGlPass
import kotlin.time.Duration

internal class TextureMatrix private constructor(
  private val fixed: FloatArray?,
  private val factors: List<(Duration) -> FloatArray>,
) {
  val varies: Boolean get() = fixed == null

  fun then(matrix: FloatArray): TextureMatrix =
    if (fixed !=
      null
    ) {
      TextureMatrix(multiply(fixed, matrix), emptyList())
    } else {
      TextureMatrix(null, factors + { matrix })
    }

  fun at(compositionTime: Duration): FloatArray =
    fixed ?: factors.fold(IDENTITY.copyOf()) { combined, factor -> multiply(combined, factor(compositionTime)) }

  companion object {
    fun of(passes: List<WebGlPass>): TextureMatrix {
      val factors = mutableListOf<(Duration) -> FloatArray>()
      var run = IDENTITY.copyOf()
      for (pass in passes) {
        val timed = pass.textureMatrixAt
        if (timed == null) {
          run = multiply(run, pass.uniforms[TEX_MATRIX_UNIFORM] ?: IDENTITY)
          continue
        }
        val before = run
        factors += { before }
        factors += timed
        run = IDENTITY.copyOf()
      }
      if (factors.isEmpty()) return TextureMatrix(run, emptyList())
      val after = run
      factors += { after }
      return TextureMatrix(null, factors)
    }
  }
}

private fun multiply(
  left: FloatArray,
  right: FloatArray,
): FloatArray {
  val out = FloatArray(9)
  for (c in 0 until 3) {
    for (r in 0 until 3) {
      var sum = 0f
      for (k in 0 until 3) sum += left[k * 3 + r] * right[c * 3 + k]
      out[c * 3 + r] = sum
    }
  }
  return out
}

private val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
