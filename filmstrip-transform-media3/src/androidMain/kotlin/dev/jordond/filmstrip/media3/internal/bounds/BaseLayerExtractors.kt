package dev.jordond.filmstrip.media3.internal.bounds

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import dev.jordond.filmstrip.media.hevcBaseLayer

@UnstableApi
internal class BaseLayerExtractors(
  val extractors: ExtractorsFactory,
) : ExtractorsFactory {
  override fun createExtractors(): Array<Extractor> = extractors.createExtractors().baseLayer()

  override fun createExtractors(
    uri: Uri,
    responseHeaders: Map<String, List<String>>,
  ): Array<Extractor> = extractors.createExtractors(uri, responseHeaders).baseLayer()

  override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory =
    apply { extractors.setSubtitleParserFactory(subtitleParserFactory) }

  @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
  override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory =
    apply { extractors.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled) }

  override fun setParseHagcMetadata(parseHagcMetadata: Boolean): ExtractorsFactory =
    apply { extractors.setParseHagcMetadata(parseHagcMetadata) }

  private fun Array<Extractor>.baseLayer(): Array<Extractor> = map { BaseLayerExtractor(it) }.toTypedArray()
}

@UnstableApi
private class BaseLayerExtractor(
  private val extractor: Extractor,
) : Extractor by extractor {
  private val tracks = mutableMapOf<Int, BaseLayerTrack>()

  override fun init(output: ExtractorOutput) {
    tracks.clear()
    extractor.init(
      object : ExtractorOutput {
        override fun track(
          id: Int,
          type: Int,
        ): TrackOutput {
          val track = output.track(id, type)
          return if (type == C.TRACK_TYPE_VIDEO) tracks.getOrPut(id) { BaseLayerTrack(track) } else track
        }

        override fun endTracks() = output.endTracks()

        override fun seekMap(seekMap: SeekMap) = output.seekMap(seekMap)
      },
    )
  }

  override fun seek(
    position: Long,
    timeUs: Long,
  ) {
    tracks.values.forEach { it.clear() }
    extractor.seek(position, timeUs)
  }

  override fun getSniffFailureDetails(): List<SniffFailure> = extractor.sniffFailureDetails

  override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation
}

@UnstableApi
internal class BaseLayerTrack(
  private val output: TrackOutput,
) : TrackOutput {
  private var layered = false
  private val held = HeldSamples()

  fun clear() = held.clear()

  override fun durationUs(durationUs: Long) = output.durationUs(durationUs)

  override fun format(format: Format) {
    if (format.sampleMimeType != MimeTypes.VIDEO_H265) return output.format(format)
    val sets = format.initializationData
    val base = sets.map(::hevcBaseLayer)
    if (base.indices.all { base[it] === sets[it] }) return output.format(format)
    layered = true
    output.format(format.buildUpon().setInitializationData(base).build())
  }

  override fun sampleData(
    input: DataReader,
    length: Int,
    allowEndOfInput: Boolean,
    sampleDataPart: Int,
  ): Int {
    if (!layered) return output.sampleData(input, length, allowEndOfInput, sampleDataPart)
    return held.read(input, length, allowEndOfInput)
  }

  override fun sampleData(
    data: ParsableByteArray,
    length: Int,
    sampleDataPart: Int,
  ) {
    if (!layered) return output.sampleData(data, length, sampleDataPart)
    held.read(data, length)
  }

  override fun sampleMetadata(
    timeUs: Long,
    flags: Int,
    size: Int,
    offset: Int,
    cryptoData: TrackOutput.CryptoData?,
  ) {
    if (!layered) return output.sampleMetadata(timeUs, flags, size, offset, cryptoData)
    val sample = held.take(size, offset)
    val base = if (cryptoData == null) hevcBaseLayer(sample) else sample
    output.sampleData(ParsableByteArray(base), base.size)
    output.sampleMetadata(timeUs, flags, base.size, 0, cryptoData)
  }
}
