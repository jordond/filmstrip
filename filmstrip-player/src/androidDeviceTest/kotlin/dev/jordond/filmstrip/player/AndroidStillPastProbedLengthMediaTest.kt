package dev.jordond.filmstrip.player

import android.media.MediaExtractor
import android.media.MediaFormat
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media3.media3Backend
import dev.jordond.filmstrip.still.StillResult
import dev.jordond.filmstrip.still.StillSpec
import dev.jordond.filmstrip.still.still
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.assertions.withClue
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class AndroidStillPastProbedLengthMediaTest {
  @Test
  fun aStillRendersAClipWhoseFramesRunPastItsProbedLength() =
    runTest(timeout = TIMEOUT) {
      withContext(Dispatchers.Default) {
        val source = shortenedMovieHeader()
        val filmstrip = Filmstrip(contractContext()) { media3Backend() }
        val probed = filmstrip.probe(source).shouldBeInstanceOf<ProbeResult.Success>()
        withClue("the fixture's frames do not run past its probed length") {
          videoTrackDurationUs(source.path) shouldBeGreaterThan probed.info.duration.inWholeMicroseconds
        }

        val still =
          filmstrip.still(
            compositionOf { clip(source) },
            at = Duration.ZERO,
            to = MediaSink.Temporary,
            spec = StillSpec(heightPx = HEIGHT_PX),
          )

        val written = still.shouldBeInstanceOf<StillResult.Success>()
        written.size.height shouldBe HEIGHT_PX
      }
    }

  @Test
  fun anExportRunsAClipWhoseFramesRunPastItsProbedLengthToItsEnd() =
    runTest(timeout = TIMEOUT) {
      withContext(Dispatchers.Default) {
        val source = shortenedMovieHeader()
        val probed =
          Filmstrip(contractContext()) { media3Backend() }
            .probe(source)
            .shouldBeInstanceOf<ProbeResult.Success>()
            .info.duration

        val exported = export(compositionOf { clip(source) })

        videoTrackDurationUs(exported.path) shouldBeGreaterThan (probed - LAST_FRAME_SLACK).inWholeMicroseconds
      }
    }

  private fun shortenedMovieHeader(): MediaSource.Path {
    val fixture = androidFixtureClip().shouldBeInstanceOf<MediaSource.Path>()
    val bytes = File(fixture.path).readBytes()
    val buffer = ByteBuffer.wrap(bytes)
    val header = buffer.movieHeaderAt()
    val versionOne = bytes[header] == VERSION_ONE
    val timescale = buffer.getInt(header + if (versionOne) V1_TIMESCALE_OFFSET else V0_TIMESCALE_OFFSET).toLong()
    val shortUnits = videoTrackDurationUs(fixture.path) * timescale / MICROS_PER_SECOND - 1
    if (versionOne) {
      buffer.putLong(header + V1_TIMESCALE_OFFSET + Int.SIZE_BYTES, shortUnits)
    } else {
      buffer.putInt(header + V0_TIMESCALE_OFFSET + Int.SIZE_BYTES, shortUnits.toInt())
    }
    val shortened = File(contractContext().cacheDir, "short-mvhd-${File(fixture.path).name}")
    shortened.writeAtomically { it.write(bytes) }
    return MediaSource.of(shortened.path).shouldBeInstanceOf<MediaSource.Path>()
  }

  private fun ByteBuffer.movieHeaderAt(): Int {
    val tag = MVHD.toByteArray(Charsets.US_ASCII)
    for (at in 0 until limit() - tag.size) {
      if (tag.indices.all { get(at + it) == tag[it] }) return at + tag.size
    }
    fail("the fixture has no mvhd box")
  }

  private fun videoTrackDurationUs(path: String): Long {
    val extractor = MediaExtractor().apply { setDataSource(path) }
    try {
      val video =
        (0 until extractor.trackCount)
          .map(extractor::getTrackFormat)
          .first { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
      return video.getLong(MediaFormat.KEY_DURATION)
    } finally {
      extractor.release()
    }
  }

  private companion object {
    const val MVHD = "mvhd"
    const val VERSION_ONE: Byte = 1
    const val V0_TIMESCALE_OFFSET = 12
    const val V1_TIMESCALE_OFFSET = 20
    const val MICROS_PER_SECOND = 1_000_000L
    const val HEIGHT_PX = 240
    val TIMEOUT: Duration = 2.minutes
    val LAST_FRAME_SLACK: Duration = 100.milliseconds
  }
}
