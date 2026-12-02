package dev.jordond.filmstrip.media3.internal

import android.content.Context
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.PassthroughShaderProgram
import kotlin.math.abs

internal data class SlotRestamp(
  val fromUs: Long,
  val toUs: Long,
  val toleranceUs: Long = STAMP_TOLERANCE_US,
) : GlEffect {
  val inverse: SlotRestamp get() = SlotRestamp(toUs, fromUs, toleranceUs)

  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = RestampProgram(this)
}

private class RestampProgram(
  private val restamp: SlotRestamp,
) : PassthroughShaderProgram() {
  override fun queueInputFrame(
    glObjectsProvider: GlObjectsProvider,
    inputTexture: GlTextureInfo,
    presentationTimeUs: Long,
  ) {
    super.queueInputFrame(
      glObjectsProvider,
      inputTexture,
      if (abs(presentationTimeUs - restamp.fromUs) <= restamp.toleranceUs) restamp.toUs else presentationTimeUs,
    )
  }
}

private const val STAMP_TOLERANCE_US = 2L
