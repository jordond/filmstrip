package dev.jordond.filmstrip.media3.internal.alpha

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.hevcAlphaIsKey
import dev.jordond.filmstrip.media.hevcAlphaLayer
import dev.jordond.filmstrip.media.hevcAlphaSets
import dev.jordond.filmstrip.media3.internal.bounds.HeldSamples
import java.io.EOFException

@UnstableApi
internal class HevcAlphaSamples : AlphaSamples {
  private val held = HeldSamples()

  override val codec: CodecKind = CodecKind.Hevc

  override val reorder: Int = ALPHA_REORDER_FRAMES

  override val data: TrackOutput =
    object : TrackOutput by DiscardOutput {
      override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int,
      ): Int = held.read(input, length, allowEndOfInput)

      override fun sampleData(
        data: ParsableByteArray,
        length: Int,
        sampleDataPart: Int,
      ) = held.read(data, length)
    }

  override fun extractorFor(input: ExtractorInput): Extractor? =
    listOf(
      FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED),
      Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED),
      MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED),
    ).firstOrNull { extractor ->
      try {
        extractor.sniff(input)
      } catch (short: EOFException) {
        false
      } finally {
        input.resetPeekPosition()
      }
    }

  override fun chose(track: Int) = Unit

  override fun payloadOf(
    size: Int,
    offset: Int,
  ): ByteArray? = hevcAlphaLayer(held.take(size, offset))

  override fun isKey(payload: ByteArray): Boolean = hevcAlphaIsKey(payload)

  override fun setsOf(format: Format): ByteArray? = format.initializationData.firstOrNull()?.let(::hevcAlphaSets)

  override fun clear() = held.clear()
}
