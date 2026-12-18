package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import io.kotest.matchers.collections.shouldNotBeEmpty
import java.io.IOException

internal data class Sample(
  val timeUs: Long,
  val flags: Int,
  val bytes: List<Byte>,
)

@UnstableApi
internal class Recorder(
  val type: Int,
) : TrackOutput {
  var format: Format? = null
  var lengthUs = C.TIME_UNSET
  val samples = mutableListOf<Sample>()
  private var data = emptyList<Byte>()

  fun clear() {
    samples.clear()
    data = emptyList()
  }

  override fun durationUs(durationUs: Long) {
    lengthUs = durationUs
  }

  override fun format(format: Format) {
    this.format = format
  }

  override fun sampleData(
    input: DataReader,
    length: Int,
    allowEndOfInput: Boolean,
    sampleDataPart: Int,
  ): Int {
    val chunk = ByteArray(length)
    val read = input.read(chunk, 0, length)
    if (read > 0) data = data + chunk.take(read)
    return read
  }

  override fun sampleData(
    data: ParsableByteArray,
    length: Int,
    sampleDataPart: Int,
  ) {
    val chunk = ByteArray(length)
    data.readBytes(chunk, 0, length)
    this.data = this.data + chunk.toList()
  }

  override fun sampleMetadata(
    timeUs: Long,
    flags: Int,
    size: Int,
    offset: Int,
    cryptoData: TrackOutput.CryptoData?,
  ) {
    val end = data.size - offset
    samples += Sample(timeUs, flags, data.subList(end - size, end))
    data = data.drop(end)
  }
}

@UnstableApi
internal class Run(
  private val bytes: ByteArray,
  lone: LoneTrack?,
  private val chunk: Int = Int.MAX_VALUE,
  private val failAt: Int = -1,
  baseLayer: Boolean = false,
  subtitles: SubtitleParser.Factory = SubtitleParser.Factory.UNSUPPORTED,
  private val knownLength: Boolean = true,
  private val zeros: Long = 0,
) {
  private val mp4 = Mp4Extractor(subtitles)
  private val extractor: Extractor = wrapped(lone, baseLayer)
  private val byId = sortedMapOf<Int, Recorder>()
  private val holder = PositionHolder()
  private var input: ExtractorInput = inputAt(0)
  private var reads = 0
  var heldBytes = 0L
    private set
  val announced = mutableListOf<Pair<Int, Int>>()
  var ends = 0
  var maps = 0
  lateinit var map: SeekMap

  val tracks: List<Recorder> get() = byId.values.toList()

  private val whole by lazy {
    drain()
    tracks.map { it.type to it.samples.toList() }
  }

  init {
    extractor.init(
      object : ExtractorOutput {
        override fun track(
          id: Int,
          type: Int,
        ): TrackOutput {
          announced += id to type
          return byId.getOrPut(id) { Recorder(type) }
        }

        override fun endTracks() {
          ends++
        }

        override fun seekMap(seekMap: SeekMap) {
          maps++
          map = seekMap
        }
      },
    )
    while (!this::map.isInitialized) check(step()) { "The file ended before its tracks." }
  }

  fun kept(lone: LoneTrack): List<Recorder> = tracks.filter { it.type == lone.type }

  fun texts(): List<Recorder> = tracks.filter { it.type == C.TRACK_TYPE_TEXT }

  fun fromStart(type: Int): List<List<Sample>> =
    whole.filter { it.first == type }.map { it.second.also { samples -> samples.shouldNotBeEmpty() } }

  private fun drain() {
    while (step()) Unit
  }

  fun seekTo(timeUs: Long) = readFrom(map.getSeekPoints(timeUs).first.position, timeUs)

  fun readFrom(
    position: Long,
    timeUs: Long,
  ) {
    tracks.forEach { it.clear() }
    extractor.seek(position, timeUs)
    input = inputAt(position)
    drain()
  }

  fun tableBytes(): Long =
    (mp4.field("tracks") as Array<*>).sumOf { track ->
      val table = checkNotNull(checkNotNull(track).field("sampleTable"))
      (table.field("offsets") as LongArray).size * 8L +
        (table.field("timestampsUs") as LongArray).size * 8L +
        (table.field("sizes") as IntArray).size * 4L +
        (table.field("flags") as IntArray).size * 4L
    }

  private fun wrapped(
    lone: LoneTrack?,
    baseLayer: Boolean,
  ): Extractor {
    val plain = ExtractorsFactory { arrayOf(mp4) }
    val narrowed = if (lone == null) plain else LoneTrackExtractors(plain, lone)
    return (if (baseLayer) BaseLayerExtractors(narrowed) else narrowed).createExtractors().single()
  }

  private fun step(): Boolean {
    val result =
      try {
        extractor.read(input, holder)
      } catch (failed: Dropped) {
        input = inputAt(input.position)
        return true
      }
    if (result == Extractor.RESULT_SEEK) input = inputAt(holder.position)
    return result != Extractor.RESULT_END_OF_INPUT
  }

  private fun inputAt(position: Long): ExtractorInput = Holding(readerAt(position)) { heldBytes = maxOf(heldBytes, it) }

  private fun readerAt(position: Long): ExtractorInput {
    var at = position
    val size = bytes.size + zeros
    return DefaultExtractorInput(
      { target, offset, length ->
        if (reads++ == failAt) throw Dropped()
        val read = minOf(length.toLong(), chunk.toLong(), size - at).toInt()
        if (read <= 0) {
          C.RESULT_END_OF_INPUT
        } else {
          val stored = (bytes.size - at).coerceIn(0, read.toLong()).toInt()
          if (stored > 0) bytes.copyInto(target, offset, at.toInt(), at.toInt() + stored)
          target.fill(0, offset + stored, offset + read)
          at += read
          read
        }
      },
      position,
      if (knownLength) size else C.LENGTH_UNSET.toLong(),
    )
  }

  private fun Any.field(name: String): Any? = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
}

private class Dropped : IOException()

@UnstableApi
private class Holding(
  private val input: ExtractorInput,
  private val held: (Long) -> Unit,
) : ExtractorInput by input {
  override fun peek(
    target: ByteArray,
    offset: Int,
    length: Int,
  ): Int = input.peek(target, offset, length).also { measure() }

  override fun peekFully(
    target: ByteArray,
    offset: Int,
    length: Int,
    allowEndOfInput: Boolean,
  ): Boolean = input.peekFully(target, offset, length, allowEndOfInput).also { measure() }

  override fun peekFully(
    target: ByteArray,
    offset: Int,
    length: Int,
  ) = input.peekFully(target, offset, length).also { measure() }

  override fun advancePeekPosition(
    length: Int,
    allowEndOfInput: Boolean,
  ): Boolean = input.advancePeekPosition(length, allowEndOfInput).also { measure() }

  override fun advancePeekPosition(length: Int) = input.advancePeekPosition(length).also { measure() }

  private fun measure() = held(input.peekPosition - input.position)
}
