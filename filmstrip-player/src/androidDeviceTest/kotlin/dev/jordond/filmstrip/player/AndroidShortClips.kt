package dev.jordond.filmstrip.player

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.trackOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.ClipParityBackend
import dev.jordond.filmstrip.player.contract.ShortClipBackend
import dev.jordond.filmstrip.player.contract.ShortClipEverySlotContractTest
import dev.jordond.filmstrip.player.contract.ShortClipOffGridContractTest
import dev.jordond.filmstrip.player.contract.ShortClipSeamContractTest
import dev.jordond.filmstrip.player.contract.ShortClipSlotContractTest
import dev.jordond.filmstrip.player.contract.ShortClipTieContractTest
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.Assume.assumeFalse
import java.io.File
import java.nio.ByteBuffer
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal object AndroidShortClips : ShortClipBackend, ClipParityBackend by AndroidClipParity {
  override fun frameReadLead(rate: FrameRate): Duration = Duration.ZERO

  override suspend fun forgetStaleSeamExport(composition: Composition): Boolean =
    staleSeamExportsHappen && forgetAndroidExport(composition)

  override val writesHeldTail: Boolean get() = false

  override suspend fun writtenFrameCount(composition: Composition): Long {
    val extractor = MediaExtractorCompat().apply { setDataSource(Uri.fromFile(androidExportedFile(composition)), 0L) }
    try {
      extractor.selectTrack(extractor.trackOf("video/") ?: fail("the file holds no video"))
      var frames = 0L
      while (extractor.sampleTrackIndex >= 0) {
        frames++
        extractor.advance()
      }
      return frames
    } finally {
      extractor.release()
    }
  }

  override suspend fun syncSampleTimes(source: MediaSource): List<Duration> {
    val path = source.shouldBeInstanceOf<MediaSource.Path>().path
    val extractor = MediaExtractorCompat().apply { setDataSource(Uri.fromFile(File(path)), 0L) }
    try {
      extractor.selectTrack(extractor.trackOf("video/") ?: fail("the source holds no video"))
      val times = mutableListOf<Duration>()
      while (extractor.sampleTrackIndex >= 0) {
        if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) times += extractor.sampleTime.microseconds
        extractor.advance()
      }
      return times
    } finally {
      extractor.release()
    }
  }

  override fun noSyncSampleAt(
    at: Duration,
    times: List<Duration>,
  ): Nothing {
    assumeFalse("$OMX_ENCODER writes no sync sample at $at, only at $times", exportVideoEncoder == OMX_ENCODER)
    fail("the source holds no sync sample at $at, only at $times")
  }

  override suspend fun sourceAt(rate: FrameRate): MediaSource = retimed(movingSource(), rate, "short-clip")

  fun keyedSourceAt(rate: FrameRate): MediaSource = retimed(androidFixture(KEYED_FIXTURE), rate, "keyed-short-clip")

  private fun retimed(
    from: MediaSource,
    rate: FrameRate,
    name: String,
  ): MediaSource {
    val moving = from.shouldBeInstanceOf<MediaSource.Path>()
    val target = File(contractContext().cacheDir, "$name-${rate.numerator}-${rate.denominator}.mp4")
    val extractor = MediaExtractorCompat().apply { setDataSource(Uri.fromFile(File(moving.path)), 0L) }
    val muxer = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    try {
      val video = extractor.trackOf("video/") ?: fail("the moving source holds no video")
      val audio = extractor.trackOf("audio/") ?: fail("the moving source holds no audio")
      val written = listOf(video, audio).associateWith { muxer.addTrack(extractor.getTrackFormat(it)) }
      written.keys.forEach(extractor::selectTrack)
      muxer.start()
      val buffer = ByteBuffer.allocate(SAMPLE_BUFFER_BYTES)
      val info = MediaCodec.BufferInfo()
      while (true) {
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) break
        val track = extractor.sampleTrackIndex
        val time =
          if (track ==
            video
          ) {
            extractor.sampleTime * FIXTURE_FRAME_RATE * rate.denominator / rate.numerator
          } else {
            extractor.sampleTime
          }
        info.set(0, size, time, extractor.sampleFlags)
        muxer.writeSampleData(written.getValue(track), buffer, info)
        extractor.advance()
      }
      muxer.stop()
    } finally {
      muxer.release()
      extractor.release()
    }
    return MediaSource.ofPath(target.path)
  }

  private fun MediaExtractorCompat.trackOf(mimePrefix: String): Int? =
    (0 until trackCount).firstOrNull {
      getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(mimePrefix)
    }

  private const val SAMPLE_BUFFER_BYTES = 1 shl 20
  private const val KEYED_FIXTURE = "apple_export_long.mp4"
}

class AndroidShortClipSlotMediaTest : ShortClipSlotContractTest(AndroidShortClips)

class AndroidShortClipEverySlotMediaTest : ShortClipEverySlotContractTest(AndroidShortClips)

class AndroidShortClipTieMediaTest : ShortClipTieContractTest(AndroidShortClips)

class AndroidShortClipOffGridMediaTest : ShortClipOffGridContractTest(AndroidShortClips)

class AndroidShortClipSeamMediaTest : ShortClipSeamContractTest(AndroidShortClips)
