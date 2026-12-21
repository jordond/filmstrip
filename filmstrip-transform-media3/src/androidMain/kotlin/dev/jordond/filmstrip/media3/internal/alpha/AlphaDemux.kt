package dev.jordond.filmstrip.media3.internal.alpha

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import java.io.IOException

internal class AlphaPayload(
  val timeUs: Long,
  val isKey: Boolean,
  val bytes: ByteArray?,
)

@UnstableApi
internal class AlphaDemux(
  private val dataSources: DataSource.Factory,
  private val uri: Uri,
  private val samples: AlphaSamples,
  private val description: String,
) : AutoCloseable,
  AlphaPayloads {
  private val queue = ArrayDeque<AlphaPayload>()
  private val seekMap = arrayOfNulls<SeekMap>(1)
  private val extractor: Extractor
  private var dataSource: DataSource? = null
  private var input: DefaultExtractorInput? = null
  private var ended = false
  private var videoTrack = C.INDEX_UNSET
  private var skipBeforeUs = 0L

  var videoFormat: Format? = null
    private set

  override fun peek(): AlphaPayload? {
    fill()
    return queue.firstOrNull()
  }

  override fun next(): AlphaPayload? {
    fill()
    return queue.removeFirstOrNull()
  }

  private fun fill() {
    var left = alphaStepBudget(input?.length ?: C.LENGTH_UNSET.toLong())
    while (queue.isEmpty() && !ended) {
      if (Thread.currentThread().isInterrupted) fail("was read after its export was cancelled")
      if (left-- <= 0) fail("took more reads than its size allows")
      step()
    }
  }

  override fun seekTo(sourceUs: Long) {
    if (seekMap[0] == null) peek()
    var targetUs = sourceUs
    while (true) {
      position(targetUs)
      val first = next() ?: fail("has no alpha payload at ${targetUs}us")
      if (first.isKey) {
        queue.addFirst(first)
        return
      }
      if (targetUs == 0L) fail("has no alpha key frame at or before ${sourceUs}us")
      targetUs = cueBefore(first.timeUs)?.takeIf { it in 0 until targetUs } ?: 0L
    }
  }

  override fun close() {
    dataSource?.close()
    dataSource = null
  }

  private fun position(timeUs: Long) {
    val map = seekMap[0]
    val point = map?.takeIf { it.isSeekable }?.getSeekPoints(timeUs)?.first
    skipBeforeUs = point?.timeUs ?: 0L
    restart(point?.position ?: 0L, timeUs)
  }

  private fun cueBefore(timeUs: Long): Long? {
    val map = seekMap[0]?.takeIf { it.isSeekable } ?: return null
    return map
      .getSeekPoints(timeUs - 1)
      .first.timeUs
      .takeIf { it < timeUs }
  }

  private fun restart(
    bytePosition: Long,
    timeUs: Long,
  ) {
    reopen(bytePosition)
    queue.clear()
    samples.clear()
    ended = false
    extractor.seek(bytePosition, timeUs)
  }

  private fun reopen(bytePosition: Long) {
    dataSource?.close()
    val source = dataSources.createDataSource()
    val remaining =
      try {
        source.open(DataSpec(uri, bytePosition, C.LENGTH_UNSET.toLong()))
      } catch (unreadable: IOException) {
        fail("could not be opened for its alpha: ${unreadable.message}")
      }
    dataSource = source
    val length = if (remaining == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong() else bytePosition + remaining
    input = DefaultExtractorInput(source, bytePosition, length)
  }

  private fun step() {
    val holder = PositionHolder()
    val result =
      try {
        extractor.read(checkNotNull(input), holder)
      } catch (unreadable: IOException) {
        fail("could not be read for its alpha: ${unreadable.message}")
      }
    when (result) {
      Extractor.RESULT_END_OF_INPUT -> ended = true
      Extractor.RESULT_SEEK -> reopen(holder.position)
    }
  }

  private fun fail(reason: String): Nothing =
    throw Media3LoweringFailure(FilmstripError.SourceUnreadable(description, "$description $reason"))

  private val output =
    object : ExtractorOutput {
      override fun track(
        id: Int,
        type: Int,
      ): TrackOutput {
        if (type != C.TRACK_TYPE_VIDEO) return DiscardOutput
        if (videoTrack == C.INDEX_UNSET) {
          videoTrack = id
          samples.chose(id)
        }
        return if (id == videoTrack) videoOutput else DiscardOutput
      }

      override fun endTracks() = Unit

      override fun seekMap(seekMap: SeekMap) {
        this@AlphaDemux.seekMap[0] = seekMap
      }
    }

  private val videoOutput =
    object : TrackOutput by samples.data {
      override fun format(format: Format) {
        videoFormat = format
      }

      override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
      ) {
        val bytes = samples.payloadOf(size, offset)
        if (timeUs < skipBeforeUs) return
        queue += AlphaPayload(timeUs, bytes == null || samples.isKey(bytes), bytes)
      }
    }

  init {
    reopen(0L)
    extractor =
      try {
        samples.extractorFor(checkNotNull(input))
      } catch (unreadable: IOException) {
        close()
        fail("could not be read for its alpha: ${unreadable.message}")
      } ?: run {
        close()
        fail("is in a container its alpha is not read from")
      }
    extractor.init(output)
  }
}

internal object DiscardOutput : TrackOutput {
  override fun format(format: Format) = Unit

  override fun sampleData(
    input: DataReader,
    length: Int,
    allowEndOfInput: Boolean,
    sampleDataPart: Int,
  ): Int {
    val scratch = ByteArray(minOf(length, SCRATCH_BYTES))
    var left = length
    while (left > 0) {
      val read = input.read(scratch, 0, minOf(left, scratch.size))
      if (read == C.RESULT_END_OF_INPUT) {
        if (allowEndOfInput) return C.RESULT_END_OF_INPUT
        throw IOException("The sample ended early.")
      }
      left -= read
    }
    return length
  }

  override fun sampleData(
    data: ParsableByteArray,
    length: Int,
    sampleDataPart: Int,
  ) = data.skipBytes(length)

  override fun sampleMetadata(
    timeUs: Long,
    flags: Int,
    size: Int,
    offset: Int,
    cryptoData: TrackOutput.CryptoData?,
  ) = Unit
}

private const val SCRATCH_BYTES = 4096

internal fun alphaStepBudget(length: Long): Long =
  if (length == C.LENGTH_UNSET.toLong()) ALPHA_UNKNOWN_LENGTH_STEPS else length + ALPHA_STEP_SLACK

private const val ALPHA_UNKNOWN_LENGTH_STEPS = 1L shl 24

private const val ALPHA_STEP_SLACK = 64L
