package dev.jordond.filmstrip.media3.internal.bounds

import android.text.TextUtils
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlin.test.AfterTest
import kotlin.test.BeforeTest

@UnstableApi
abstract class LoneTrackCase {
  private val logLevel = Log.getLogLevel()

  @BeforeTest
  fun stubTextUtils() {
    mockkStatic(TextUtils::class)
    every { TextUtils.isEmpty(any()) } answers { firstArg<CharSequence?>().isNullOrEmpty() }
    Log.setLogLevel(Log.LOG_LEVEL_OFF)
  }

  @AfterTest
  fun unstubTextUtils() {
    unmockkStatic(TextUtils::class)
    Log.setLogLevel(logLevel)
  }

  internal fun read(
    bytes: ByteArray,
    lone: LoneTrack,
  ): Pair<Run, Run> = Run(bytes, null) to Run(bytes, lone)

  internal fun narrows(
    bytes: ByteArray,
    lone: LoneTrack,
  ) {
    val (plain, narrowed) = read(bytes, lone)
    val hidden = LoneTrack.entries.single { it != lone }
    plain.announced
      .map { it.second }
      .toSet()
      .containsAll(LoneTrack.entries.map { it.type }) shouldBe true
    narrowed.matches(plain, lone)
    narrowed.announced.map { it.second } shouldBe plain.announced.map { it.second }.filter { it != hidden.type }
    narrowed.tableBytes() shouldBeLessThan plain.tableBytes()
  }

  internal fun passes(
    name: String,
    bytes: ByteArray,
    lone: LoneTrack,
  ) {
    val (plain, narrowed) = read(bytes, lone)
    (name to narrowed.announced) shouldBe (name to plain.announced)
    (name to narrowed.tableBytes()) shouldBe (name to plain.tableBytes())
    narrowed.matches(plain, LoneTrack.Audio)
    narrowed.matches(plain, LoneTrack.Video)
  }

  internal fun Run.matches(
    plain: Run,
    lone: LoneTrack,
  ) {
    map.durationUs shouldBe plain.map.durationUs
    val hidesVideo =
      listOf(plain, this).map { run -> run.tracks.any { it.type == C.TRACK_TYPE_VIDEO } } == listOf(true, false)
    listOf(kept(lone) to plain.kept(lone), texts() to plain.texts()).forEach { (own, expected) ->
      own.map { it.format } shouldBe expected.map { if (hidesVideo) it.format?.inAudioFile() else it.format }
      own.map { it.lengthUs } shouldBe expected.map { it.lengthUs }
    }
    listOf(lone.type, C.TRACK_TYPE_TEXT).forEach { fromStart(it) shouldBe plain.fromStart(it) }
    for (timeUs in listOf(1L, 400_000L, 1_234_567L, 1_900_000L, map.durationUs)) {
      seekTo(timeUs)
      plain.seekTo(timeUs)
      kept(lone).map { it.samples } shouldBe plain.kept(lone).map { it.samples }
      texts().map { it.samples } shouldBe plain.texts().map { it.samples }
    }
  }

  private fun Format.inAudioFile(): Format = buildUpon().setContainerMimeType(MimeTypes.AUDIO_MP4).build()
}

internal fun video(
  samples: Int = 60,
  sampleBytes: Int = 40,
  edits: Pair<Int, Int>? = null,
  editsAfterMedia: Boolean = false,
  handlerLast: Boolean = false,
  largeSize: Boolean = false,
  movieDuration: Int? = null,
  mediaDuration: Int? = null,
  entry: String = "H263",
  paddingBeforeMedia: Int = 0,
  brokenMediaSize: Boolean = false,
  perChunk: Int = 1,
  countedSamples: Int = samples,
  nestedEdits: Int = 0,
  chapters: Int? = null,
) = Mp4TrackSpec(
  handler = "vide",
  samples = samples,
  timescale = 30_000,
  sampleTicks = 1000,
  sampleBytes = sampleBytes,
  entry = entry,
  syncEvery = 12,
  movieDuration = movieDuration,
  mediaDuration = mediaDuration,
  edits = edits,
  editsAfterMedia = editsAfterMedia,
  handlerLast = handlerLast,
  largeSize = largeSize,
  paddingBeforeMedia = paddingBeforeMedia,
  brokenMediaSize = brokenMediaSize,
  perChunk = perChunk,
  countedSamples = countedSamples,
  nestedEdits = nestedEdits,
  chapters = chapters,
)

internal fun audio(
  samples: Int = 100,
  sampleBytes: Int = 13,
  edits: Pair<Int, Int>? = null,
  largeSize: Boolean = false,
  perChunk: Int = 1,
  chapters: Int? = null,
) = Mp4TrackSpec(
  handler = "soun",
  samples = samples,
  timescale = 8000,
  sampleTicks = 160,
  sampleBytes = sampleBytes,
  entry = "samr",
  edits = edits,
  largeSize = largeSize,
  perChunk = perChunk,
  chapters = chapters,
)

internal fun text(
  entry: String = "tx3g",
  sampleBytes: Int = 10,
) = Mp4TrackSpec(
  handler = "text",
  samples = 4,
  timescale = 1000,
  sampleTicks = 500,
  sampleBytes = sampleBytes,
  entry = entry,
)
