package dev.jordond.filmstrip.effects.color

import androidx.media3.effect.RgbMatrix

internal class ColorMatrixEffect(
  matrix: ColorMatrix,
) : RgbMatrix {
  private val columns: FloatArray = matrix.toColumnMajor4x4()

  override fun getMatrix(
    presentationTimeUs: Long,
    useHdr: Boolean,
  ): FloatArray = columns
}
