@file:OptIn(InternalFilmstripApi::class)

package dev.jordond.filmstrip.sample.ui.screen

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Paint
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.ColorMatrix
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.fusedColorMatrices
import dev.jordond.filmstrip.effects.color.then
import androidx.compose.ui.graphics.ColorMatrix as ComposeColorMatrix

internal fun Modifier.colorGraded(effects: List<EffectSpec>): Modifier {
  val matrix =
    effects.fusedColorMatrices().fold(ColorMatrix.Identity) { folded, entry ->
      colorMatrixOf(entry.spec)?.let(folded::then) ?: folded
    }
  if (matrix == ColorMatrix.Identity) return this

  return drawWithCache {
    val paint = Paint().apply { colorFilter = ColorFilter.colorMatrix(matrix.toComposeColorMatrix()) }
    onDrawWithContent {
      val canvas = drawContext.canvas
      canvas.saveLayer(size.toRect(), paint)
      drawContent()
      canvas.restore()
    }
  }
}

private fun ColorMatrix.toComposeColorMatrix(): ComposeColorMatrix =
  ComposeColorMatrix(
    floatArrayOf(
      rr,
      rg,
      rb,
      0f,
      rBias * CODE_RANGE,
      gr,
      gg,
      gb,
      0f,
      gBias * CODE_RANGE,
      br,
      bg,
      bb,
      0f,
      bBias * CODE_RANGE,
      0f,
      0f,
      0f,
      1f,
      0f,
    ),
  )

private const val CODE_RANGE = 255f
