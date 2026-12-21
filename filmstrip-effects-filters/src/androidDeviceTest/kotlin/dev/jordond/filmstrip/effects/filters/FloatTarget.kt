package dev.jordond.filmstrip.effects.filters

import android.opengl.GLES20
import android.opengl.GLES30

internal fun allocateFloatTarget(
  width: Int,
  height: Int,
) {
  GLES20.glTexImage2D(
    GLES20.GL_TEXTURE_2D,
    0,
    GLES30.GL_RGBA32F,
    width,
    height,
    0,
    GLES20.GL_RGBA,
    GLES20.GL_FLOAT,
    null,
  )
  GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, 0)
}
