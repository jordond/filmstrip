package dev.jordond.filmstrip.media3

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.inspector.MediaExtractorCompat
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import androidx.media3.muxer.SeekableMuxerOutput
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.trackOf
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.ByteBuffer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

internal fun videoSampleTimes(file: File): List<Duration> =
  MediaExtractorCompat().releasing { extractor ->
    extractor.setDataSource(Uri.fromFile(file), 0L)
    extractor.selectTrack(extractor.trackOf(VIDEO))
    buildList {
      while (extractor.sampleTime >= 0) {
        add(extractor.sampleTime)
        extractor.advance()
      }
    }.sorted().map { it.microseconds }
  }

internal fun assertOnTheSlots(
  times: List<Duration>,
  slots: List<Long>,
  rate: FrameRate,
) {
  withClue("the file carries ${times.size} samples for ${slots.size} slots: $times") { times.size shouldBe slots.size }
  times.zip(slots).forEach { (time, slot) ->
    val expected = outputSlotTime(slot, rate)
    withClue("the sample at $time is more than a tick off slot $slot at $expected: $times") {
      ((time - expected).absoluteValue <= MUXER_TICK) shouldBe true
    }
  }
}

private val MUXER_TICK = 1.seconds / 90_000

internal fun videoTrackLength(file: File): Duration =
  MediaExtractorCompat().releasing { extractor ->
    extractor.setDataSource(Uri.fromFile(file), 0L)
    extractor.getTrackFormat(extractor.trackOf(VIDEO)).getLong(MediaFormat.KEY_DURATION).microseconds
  }

internal fun audioTrackLength(file: File): Duration =
  MediaExtractorCompat().releasing { extractor ->
    extractor.setDataSource(Uri.fromFile(file), 0L)
    extractor.getTrackFormat(extractor.trackOf(AUDIO)).getLong(MediaFormat.KEY_DURATION).microseconds
  }

internal fun writePictureEndingInsideItsLastFrame(
  source: File,
  target: File,
  lastFrameLasts: Duration,
): Duration {
  target.delete()
  val extractor = MediaExtractorCompat().apply { setDataSource(Uri.fromFile(source), 0L) }
  val muxer = Mp4Muxer.Builder(SeekableMuxerOutput.of(target.path)).build()
  try {
    val index = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).isVideo() }
    extractor.selectTrack(index)
    val track = muxer.addTrack(MediaFormatUtil.createFormatFromMediaFormat(extractor.getTrackFormat(index)))

    val buffer = ByteBuffer.allocate(SAMPLE_BUFFER_BYTES)
    var syncs = 0
    var last = 0L
    while (extractor.sampleTime >= 0 && syncs < 2) {
      val sync = (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
      if (sync) syncs++
      last = maxOf(last, extractor.sampleTime)
      buffer.clear()
      val size = extractor.readSampleData(buffer, 0)
      buffer.limit(size)
      val flags = if (sync) C.BUFFER_FLAG_KEY_FRAME else 0
      muxer.writeSampleData(track, buffer, BufferInfo(extractor.sampleTime, size, flags))
      extractor.advance()
    }
    val end = BufferInfo(last + lastFrameLasts.inWholeMicroseconds, 0, C.BUFFER_FLAG_END_OF_STREAM)
    muxer.writeSampleData(track, ByteBuffer.allocate(0), end)
    return last.microseconds
  } finally {
    extractor.release()
    muxer.close()
  }
}

private fun MediaFormat.isVideo(): Boolean = getString(MediaFormat.KEY_MIME)?.startsWith(VIDEO) == true

private inline fun <T> MediaExtractorCompat.releasing(block: (MediaExtractorCompat) -> T): T =
  try {
    block(this)
  } finally {
    release()
  }

private fun MediaExtractorCompat.trackOf(kind: String): Int =
  (0 until trackCount).first { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(kind) == true }

private const val VIDEO = "video/"

private const val AUDIO = "audio/"

private const val SAMPLE_BUFFER_BYTES = 4 * 1024 * 1024
