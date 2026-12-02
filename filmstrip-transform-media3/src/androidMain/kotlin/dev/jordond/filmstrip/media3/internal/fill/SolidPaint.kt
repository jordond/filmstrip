package dev.jordond.filmstrip.media3.internal.fill

import android.content.Context
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.FullFramePass

internal class SolidPaint(
  private val color: Int,
  private val transfer: HdrTransfer? = null,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram =
    FullFramePass(useHdr, FRAGMENT_SHADER, samplesInput = false) { setFloatsUniform("uPaint", paintOf(useHdr)) }

  fun paintOf(useHdr: Boolean): FloatArray =
    fillComponents(color, transfer.takeIf { useHdr }) + (color ushr ALPHA_SHIFT) / OPAQUE

  override fun equals(other: Any?): Boolean =
    this === other || (other is SolidPaint && color == other.color && transfer == other.transfer)

  override fun hashCode(): Int = HASH * color + transfer.hashCode()

  private companion object {
    const val HASH = 31
    const val ALPHA_SHIFT = 24
    const val OPAQUE = 255f
  }
}

private val FRAGMENT_SHADER =
  """
  #version 100
  precision highp float;
  uniform vec4 uPaint;
  void main() {
    gl_FragColor = uPaint;
  }
  """.trimIndent()
