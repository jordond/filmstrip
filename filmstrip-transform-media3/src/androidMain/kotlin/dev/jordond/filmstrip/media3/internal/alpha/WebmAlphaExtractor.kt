package dev.jordond.filmstrip.media3.internal.alpha

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser

@UnstableApi
internal class WebmAlphaExtractor : MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED, 0) {
  private var pending: ByteArray? = null

  var alphaTrackNumber: Int = C.INDEX_UNSET

  fun takePayload(): ByteArray? = pending.also { pending = null }

  override fun handleBlockAdditionalData(
    track: Track,
    blockAdditionalId: Int,
    input: ExtractorInput,
    contentSize: Int,
  ) {
    if (blockAdditionalId == ALPHA_BLOCK_ADDITIONAL_ID && track.number == alphaTrackNumber &&
      track.codecId in ALPHA_CODEC_IDS
    ) {
      val limit = alphaPayloadLimit(track.width, track.height)
      val left = if (input.length == C.LENGTH_UNSET.toLong()) Long.MAX_VALUE else input.length - input.position
      if (contentSize > limit || contentSize > left) {
        throw ParserException.createForMalformedContainer(
          "an alpha payload claims $contentSize bytes, past the $limit its frame allows or the $left left",
          null,
        )
      }
      val payload = ByteArray(contentSize)
      input.readFully(payload, 0, contentSize)
      pending = payload
    } else {
      super.handleBlockAdditionalData(track, blockAdditionalId, input, contentSize)
    }
  }
}

internal const val ALPHA_BLOCK_ADDITIONAL_ID = 1

private val ALPHA_CODEC_IDS = setOf("V_VP8", "V_VP9")

internal const val ALPHA_PAYLOAD_BYTES_PER_TEXEL = 2L

internal const val ALPHA_PAYLOAD_FLOOR_BYTES = 1024L

internal fun alphaPayloadLimit(
  width: Int,
  height: Int,
): Long = ALPHA_PAYLOAD_FLOOR_BYTES + maxOf(width, 0).toLong() * maxOf(height, 0) * ALPHA_PAYLOAD_BYTES_PER_TEXEL
