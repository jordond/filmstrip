package dev.jordond.filmstrip.media3.internal.encoder

import androidx.media3.common.Format
import androidx.media3.transformer.Codec

internal class AacPriming(
  private val delegate: Codec,
  val primingFrames: Long,
) : Codec by delegate {
  override fun getOutputFormat(): Format? =
    delegate.outputFormat
      ?.buildUpon()
      ?.setEncoderDelay(primingFrames.toInt())
      ?.build()
}

internal fun aacPrimed(created: Codec): Codec =
  aacPrimingFrames(created.name)?.let { AacPriming(created, it) } ?: created

internal fun aacPrimingFrames(encoder: String): Long? =
  when (encoder) {
    CODEC2_AAC_ENCODER, OMX_AAC_ENCODER -> AAC_PRIMING_FRAMES
    else -> null
  }
