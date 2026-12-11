package dev.jordond.filmstrip.media3.internal.alpha

import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.TrackOutput
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.alphaPayloadIsKeyFrame

@UnstableApi
internal interface AlphaSamples {
  val codec: CodecKind

  val reorder: Int

  val data: TrackOutput

  fun extractorFor(input: ExtractorInput): Extractor?

  fun chose(track: Int)

  fun payloadOf(
    size: Int,
    offset: Int,
  ): ByteArray?

  fun isKey(payload: ByteArray): Boolean

  fun setsOf(format: Format): ByteArray?

  fun clear()
}

@UnstableApi
internal fun alphaSamplesOf(codec: CodecKind): AlphaSamples =
  if (codec == CodecKind.Hevc) HevcAlphaSamples() else WebmAlphaSamples(codec)

@UnstableApi
internal class WebmAlphaSamples(
  override val codec: CodecKind,
) : AlphaSamples {
  private val extractor = WebmAlphaExtractor()

  override val reorder: Int = 0

  override val data: TrackOutput = DiscardOutput

  override fun extractorFor(input: ExtractorInput): Extractor = extractor

  override fun chose(track: Int) {
    extractor.alphaTrackNumber = track
  }

  override fun payloadOf(
    size: Int,
    offset: Int,
  ): ByteArray? = extractor.takePayload()

  override fun isKey(payload: ByteArray): Boolean = alphaPayloadIsKeyFrame(codec, payload)

  override fun setsOf(format: Format): ByteArray? = null

  override fun clear() = Unit
}
