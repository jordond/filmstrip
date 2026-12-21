package dev.jordond.filmstrip.media3.internal

import android.content.Context
import android.graphics.Matrix
import androidx.media3.common.Effect
import androidx.media3.common.util.Size
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.RgbMatrix
import dev.jordond.filmstrip.effects.color.HdrColorMatrixEffect
import dev.jordond.filmstrip.effects.color.HdrColorMatrixShaderProgram
import kotlin.concurrent.Volatile

internal sealed interface LiveSlot {
  val effect: Effect

  fun swapTo(next: Effect): SlotSwap?
}

internal fun interface SlotSwap {
  fun install()
}

internal class LiveRgbMatrix(
  initial: RgbMatrix,
) : RgbMatrix,
  LiveSlot {
  @Volatile
  private var delegate: RgbMatrix = initial

  override val effect: Effect get() = this

  override fun getMatrix(
    presentationTimeUs: Long,
    useHdr: Boolean,
  ): FloatArray = delegate.getMatrix(presentationTimeUs, useHdr)

  override fun isNoOp(
    inputWidth: Int,
    inputHeight: Int,
  ): Boolean = false

  override fun swapTo(next: Effect): SlotSwap? = (next as? RgbMatrix)?.let { matrix -> SlotSwap { delegate = matrix } }
}

internal class LiveHdrColorMatrix(
  initial: HdrColorMatrixEffect,
) : GlEffect,
  LiveSlot {
  @Volatile
  private var delegate: HdrColorMatrixEffect = initial

  val current: HdrColorMatrixEffect get() = delegate

  override val effect: Effect get() = this

  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = HdrColorMatrixShaderProgram(useHdr) { delegate }

  override fun isNoOp(
    inputWidth: Int,
    inputHeight: Int,
  ): Boolean = false

  override fun swapTo(next: Effect): SlotSwap? {
    if (next !is HdrColorMatrixEffect || next.transfer != delegate.transfer) return null
    return SlotSwap { delegate = next }
  }
}

internal class LiveMatrixTransformation(
  initial: MatrixTransformation,
) : MatrixTransformation,
  LiveSlot {
  @Volatile
  private var delegate: MatrixTransformation = initial

  @Volatile
  private var configured: Configured? = null

  override val effect: Effect get() = this

  override fun getMatrix(presentationTimeUs: Long): Matrix = delegate.getMatrix(presentationTimeUs)

  override fun getGlTextureMinFilter(): Int = delegate.glTextureMinFilter

  override fun configure(
    inputWidth: Int,
    inputHeight: Int,
  ): Size {
    val output = delegate.configure(inputWidth, inputHeight)
    configured = Configured(inputWidth, inputHeight, output)
    return output
  }

  override fun isNoOp(
    inputWidth: Int,
    inputHeight: Int,
  ): Boolean = false

  override fun swapTo(next: Effect): SlotSwap? {
    if (next !is MatrixTransformation) return null
    val standing = configured
    if (standing != null) {
      val output = next.configure(standing.inputWidth, standing.inputHeight)
      if (output.width != standing.output.width || output.height != standing.output.height) return null
    }
    return SlotSwap { delegate = next }
  }

  private class Configured(
    val inputWidth: Int,
    val inputHeight: Int,
    val output: Size,
  )
}

internal class LiveShutter(
  private val head: ShutterHead,
) : LiveSlot {
  override val effect: Effect get() = head

  override fun swapTo(next: Effect): SlotSwap? = (next as? ShutterHead)?.let(head::swapTo)
}

internal class FixedSlot(
  override val effect: Effect,
) : LiveSlot {
  override fun swapTo(next: Effect): SlotSwap? = if (next == effect) SlotSwap {} else null
}

internal fun liveSlotFor(effect: Effect): LiveSlot =
  when (effect) {
    is RgbMatrix -> LiveRgbMatrix(effect)
    is HdrColorMatrixEffect -> LiveHdrColorMatrix(effect)
    is MatrixTransformation -> LiveMatrixTransformation(effect)
    is ShutterHead -> LiveShutter(effect)
    else -> FixedSlot(effect)
  }
