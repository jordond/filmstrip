package dev.jordond.filmstrip.effects.geometry

import android.graphics.Matrix
import androidx.media3.effect.MatrixTransformation
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.geometry.NormalizedRect
import kotlin.time.Duration.Companion.microseconds

internal class KenBurnsTransformation(
  private val spec: KenBurns,
  private val span: TimeRange,
) : MatrixTransformation {
  override fun getMatrix(presentationTimeUs: Long): Matrix =
    spec.regionAt(presentationTimeUs.microseconds, span).toMatrix()
}

private fun NormalizedRect.toMatrix(): Matrix {
  val scaleX = 1f / width
  val scaleY = 1f / height
  val centreX = (2f * (left + right) / 2f) - 1f
  val centreY = 1f - (2f * (top + bottom) / 2f)

  return Matrix().apply {
    setScale(scaleX, scaleY)
    postTranslate(-centreX * scaleX, -centreY * scaleY)
  }
}
