package dev.jordond.filmstrip.media3.internal.bounds

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.container.Mp4Box
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackAwareSeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser

internal enum class LoneTrack(
  val type: Int,
  val hiddenHandler: Int,
) {
  Video(C.TRACK_TYPE_VIDEO, 0x736f756e),
  Audio(C.TRACK_TYPE_AUDIO, 0x76696465),
}

@UnstableApi
internal class LoneTrackExtractors(
  val extractors: ExtractorsFactory,
  private val lone: LoneTrack,
) : ExtractorsFactory {
  override fun createExtractors(): Array<Extractor> = extractors.createExtractors().lone(reopensCheaply = false)

  override fun createExtractors(
    uri: Uri,
    responseHeaders: Map<String, List<String>>,
  ): Array<Extractor> = extractors.createExtractors(uri, responseHeaders).lone(uri.opensAsFile())

  override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory =
    apply { extractors.setSubtitleParserFactory(subtitleParserFactory) }

  @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
  override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory =
    apply { extractors.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled) }

  override fun setParseHagcMetadata(parseHagcMetadata: Boolean): ExtractorsFactory =
    apply { extractors.setParseHagcMetadata(parseHagcMetadata) }

  private fun Array<Extractor>.lone(reopensCheaply: Boolean): Array<Extractor> =
    map { if (it is Mp4Extractor) LoneTrackExtractor(it, lone, reopensCheaply) else it }.toTypedArray()

  private fun Uri.opensAsFile(): Boolean = Util.isLocalFileUri(this) && path?.startsWith(ASSET_PATH) != true

  private companion object {
    const val ASSET_PATH = "/android_asset/"
  }
}

@UnstableApi
internal class LoneTrackExtractor(
  private val extractor: Mp4Extractor,
  private val lone: LoneTrack,
  private val reopensCheaply: Boolean,
) : Extractor by extractor {
  private lateinit var output: ExtractorOutput
  private val movie = MovieBoxes(lone.hiddenHandler)
  private var parsing = true
  private var hides = true
  private var rereads = false
  private var readsThroughTo = 0L
  private var passed = 0L

  override fun init(output: ExtractorOutput) {
    this.output = output
    extractor.init(HeldTracks(output))
  }

  override fun read(
    input: ExtractorInput,
    seekPosition: PositionHolder,
  ): Int {
    if (!parsing) passed = maxOf(passed, input.position)
    if (readsThroughTo > input.position) {
      input.skipFully(minOf(readsThroughTo - input.position, SKIP_BYTES).toInt())
      return Extractor.RESULT_CONTINUE
    }
    readsThroughTo = 0
    if (!rereads) {
      val shown = if (parsing && hides) MovieInput(input, movie) else input
      val result =
        try {
          extractor.read(shown, seekPosition)
        } catch (kept: KeptVisible) {
          hides = false
          rereads = true
          Extractor.RESULT_CONTINUE
        } catch (discarded: RuntimeException) {
          if (!rereads) throw discarded
          Extractor.RESULT_CONTINUE
        }
      if (!rereads) {
        if (result != Extractor.RESULT_SEEK || !readsThrough(input.position, seekPosition.position)) return result
        readsThroughTo = seekPosition.position
        return Extractor.RESULT_CONTINUE
      }
    }
    rereads = false
    extractor.init(HeldTracks(output))
    seek(0, 0)
    seekPosition.position = 0
    return Extractor.RESULT_SEEK
  }

  override fun seek(
    position: Long,
    timeUs: Long,
  ) {
    readsThroughTo = 0
    passed = 0
    if (position == 0L) {
      parsing = true
      movie.clear()
    }
    extractor.seek(position, timeUs)
  }

  override fun getSniffFailureDetails(): List<SniffFailure> = extractor.sniffFailureDetails

  override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation

  private fun readsThrough(
    from: Long,
    to: Long,
  ): Boolean {
    if (reopensCheaply || !movie.hidden || to <= from) return false
    return if (parsing) {
      to == movie.pieceEnd && movie.pieceLoaded
    } else {
      from >= passed &&
        to - from <= MEDIA3_READ_AHEAD_BYTES
    }
  }

  private inner class HeldTracks(
    private val output: ExtractorOutput,
  ) : ExtractorOutput {
    private val held = mutableListOf<HeldTrack>()

    override fun track(
      id: Int,
      type: Int,
    ): TrackOutput = HeldTrack(id, type).also { held += it }

    override fun endTracks() {
      parsing = false
      rereads = movie.hidden && held.none { it.type == lone.type }
      if (rereads) {
        hides = false
        held.forEach { it.open(DiscardingTrackOutput()) }
      } else {
        held.forEach { it.open(output.track(it.id, it.type)) }
        output.endTracks()
      }
      held.clear()
    }

    override fun seekMap(seekMap: SeekMap) {
      if (rereads) return
      output.seekMap(if (movie.hiddenUs > seekMap.durationUs) LongerSeekMap(seekMap, movie.hiddenUs) else seekMap)
    }
  }
}

private const val SKIP_BYTES = 64L * 1024
private const val MEDIA3_READ_AHEAD_BYTES = 10L * 1024 * 1024

@UnstableApi
private class MovieInput(
  private val input: ExtractorInput,
  private val movie: MovieBoxes,
) : ExtractorInput by input {
  override fun readFully(
    target: ByteArray,
    offset: Int,
    length: Int,
    allowEndOfInput: Boolean,
  ): Boolean {
    if (offset != 0 || length != Mp4Box.HEADER_SIZE) return input.readFully(target, offset, length, allowEndOfInput)
    val free = movie.freeAt(input)
    if (free != null) {
      val read = input.readFully(target, offset, length, allowEndOfInput)
      if (read) target.free(free)
      return read
    }
    val box = movie.boxAt(input)
    val read = input.readFully(target, offset, length, allowEndOfInput)
    if (read && box != null && movie.enter(box)) target.free(movie.pieceEnd - box.start)
    return read
  }

  private fun ByteArray.free(size: Long) {
    for (index in 0 until Int.SIZE_BYTES) {
      this[index] =
        (size shr (Byte.SIZE_BITS * (Int.SIZE_BYTES - 1 - index))).toByte()
    }
    FREE.copyInto(this, TYPE_AT)
  }

  private companion object {
    const val TYPE_AT = 4
    val FREE = "free".encodeToByteArray()
  }
}

@UnstableApi
private class HeldTrack(
  val id: Int,
  val type: Int,
) : TrackOutput {
  private var output: TrackOutput? = null
  private var durationUs: Long? = null
  private var format: Format? = null

  fun open(output: TrackOutput) {
    this.output = output
    durationUs?.let(output::durationUs)
    format?.let(output::format)
    format = null
  }

  override fun durationUs(durationUs: Long) {
    val output = output
    if (output != null) output.durationUs(durationUs) else this.durationUs = durationUs
  }

  override fun format(format: Format) {
    val output = output
    if (output != null) output.format(format) else this.format = format
  }

  override fun sampleData(
    input: DataReader,
    length: Int,
    allowEndOfInput: Boolean,
    sampleDataPart: Int,
  ): Int = opened().sampleData(input, length, allowEndOfInput, sampleDataPart)

  override fun sampleData(
    data: ParsableByteArray,
    length: Int,
    sampleDataPart: Int,
  ) = opened().sampleData(data, length, sampleDataPart)

  override fun sampleMetadata(
    timeUs: Long,
    flags: Int,
    size: Int,
    offset: Int,
    cryptoData: TrackOutput.CryptoData?,
  ) = opened().sampleMetadata(timeUs, flags, size, offset, cryptoData)

  private fun opened(): TrackOutput = checkNotNull(output) { "Track $id holds samples before its tracks ended." }
}

@UnstableApi
private class LongerSeekMap(
  private val map: SeekMap,
  private val lengthUs: Long,
) : TrackAwareSeekMap {
  override fun getDurationUs(): Long = lengthUs

  override fun isSeekable(): Boolean = map.isSeekable

  override fun isSeekable(trackId: Int): Boolean = (map as? TrackAwareSeekMap)?.isSeekable(trackId) ?: false

  override fun isEstimated(): Boolean = map.isEstimated

  override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints = map.getSeekPoints(timeUs)

  override fun getSeekPoints(
    timeUs: Long,
    trackId: Int,
  ): SeekMap.SeekPoints = (map as? TrackAwareSeekMap)?.getSeekPoints(timeUs, trackId) ?: map.getSeekPoints(timeUs)
}
