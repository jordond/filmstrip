package dev.jordond.filmstrip.player

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.edit.Composition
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

/**
 * The short clip contract on media3, whose frame rate setting can't write faster than a source, so a source at another
 * rate is the moving source's own samples remuxed onto that rate's frame times.
 */
internal object AndroidShortClips : ShortClipBackend, ClipParityBackend by AndroidClipParity {
  // media3's limit: the player's getFrame hands back the frame at or after the whole millisecond it is given, so a read
  // past a frame's own time lands on the next one.
  override fun frameReadLead(rate: FrameRate): Duration = Duration.ZERO

  override suspend fun forgetStaleSeamExport(composition: Composition): Boolean =
    staleSeamExportsHappen && forgetAndroidExport(composition)

  // media3's limit, androidx/media#921: its export gives a lengthened last item no more samples, so the video track
  // ends with the primary's own slots, as AndroidClipSpeedMediaTest reads it, and the preview's ends there too.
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

  // The encoder's limit: OMX.google.h264.encoder writes its one IDR at the start of the moving source, so a cell built
  // on a later sync sample has nothing to stand on.
  override fun noSyncSampleAt(
    at: Duration,
    times: List<Duration>,
  ): Nothing {
    assumeFalse("$OMX_ENCODER writes no sync sample at $at, only at $times", exportVideoEncoder == OMX_ENCODER)
    fail("the source holds no sync sample at $at, only at $times")
  }

  override suspend fun sourceAt(rate: FrameRate): MediaSource {
    val moving = movingSource().shouldBeInstanceOf<MediaSource.Path>()
    val target = File(contractContext().cacheDir, "short-clip-${rate.numerator}-${rate.denominator}.mp4")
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
    return MediaSource.of(target.path)
  }

  private fun MediaExtractorCompat.trackOf(mimePrefix: String): Int? =
    (0 until trackCount).firstOrNull {
      getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(mimePrefix)
    }

  private const val SAMPLE_BUFFER_BYTES = 1 shl 20
}

/**
 * The single slot short clip cells on media3.
 */
class AndroidShortClipSlotMediaTest : ShortClipSlotContractTest(AndroidShortClips)

/**
 * The every slot short clip cells on media3.
 */
class AndroidShortClipEverySlotMediaTest : ShortClipEverySlotContractTest(AndroidShortClips)

/**
 * The half frame tie short clip cells on media3.
 */
class AndroidShortClipTieMediaTest : ShortClipTieContractTest(AndroidShortClips)

/**
 * The off grid span short clip cells on media3.
 */
class AndroidShortClipOffGridMediaTest : ShortClipOffGridContractTest(AndroidShortClips)

/**
 * The seam short clip cells on media3.
 */
class AndroidShortClipSeamMediaTest : ShortClipSeamContractTest(AndroidShortClips)
