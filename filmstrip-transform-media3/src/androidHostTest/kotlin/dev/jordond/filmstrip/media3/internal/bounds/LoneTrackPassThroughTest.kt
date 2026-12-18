package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFailsWith

@UnstableApi
class LoneTrackPassThroughTest : LoneTrackCase() {
  @Test
  fun `an odd size fails the way the plain extractor fails`() {
    val bytes = mp4Of(video(brokenMediaSize = true), audio())

    val plain = assertFailsWith<IOException> { Run(bytes, null) }
    assertFailsWith<IOException> { Run(bytes, LoneTrack.Audio) }.message shouldBe plain.message
  }

  @Test
  fun `a file cut inside a hidden trak fails the way the plain extractor fails`() {
    val whole = mp4Of(audio(), video())
    val bytes = whole.copyOf(whole.decodeToString(throwOnInvalidSequence = false).indexOf("vide") + 40)

    val plain = assertFailsWith<IOException> { Run(bytes, null) }
    assertFailsWith<IOException> { Run(bytes, LoneTrack.Audio) }::class shouldBe plain::class
  }

  @Test
  fun `a table with a long box header fails the way the plain extractor fails`() {
    val bytes = mp4Of(video().copy(largeTables = true), audio())

    val plain = assertFailsWith<IllegalStateException> { Run(bytes, null) }
    assertFailsWith<IllegalStateException> { Run(bytes, LoneTrack.Audio) }.message shouldBe plain.message
  }

  @Test
  fun `a file with no track of the wanted kind keeps the tracks it has`() {
    val videoOnly = mp4Of(video())
    val audioOnly = mp4Of(audio(), audio(samples = 40))

    passes("video only", videoOnly, LoneTrack.Audio)
    passes("audio only", audioOnly, LoneTrack.Video)
    passes("video only at the end", mp4Of(video(), moovLast = true), LoneTrack.Audio)
    Run(videoOnly, LoneTrack.Video).matches(Run(videoOnly, null), LoneTrack.Video)
    Run(audioOnly, LoneTrack.Audio).matches(Run(audioOnly, null), LoneTrack.Audio)
  }

  @Test
  fun `tracks are announced once when a file is read again to keep them`() {
    val run = Run(mp4Of(video()), LoneTrack.Audio)

    run.announced shouldContainExactly listOf(0 to C.TRACK_TYPE_VIDEO)
    run.ends shouldBe 1
    run.maps shouldBe 1
  }

  @Test
  fun `a trak that cannot be read for certain passes through`() {
    mapOf(
      "late handler" to mp4Of(video(handlerLast = true), audio()),
      "late edits" to mp4Of(video(edits = 1500 to 0, editsAfterMedia = true), audio()),
      "late movie header" to mp4Of(video(), audio(), headerLast = true),
      "far handler" to mp4Of(video(paddingBeforeMedia = 20_000), audio()),
      "short media duration" to mp4Of(video(mediaDuration = 10), audio()),
      "no duration" to mp4Of(video(mediaDuration = 0, movieDuration = 0), audio()),
      "unknown codec" to mp4Of(video(entry = "zzzz"), audio()),
      "no counted samples" to mp4Of(video(samples = 180, countedSamples = 0), audio(samples = 200)),
      "no samples" to mp4Of(video(samples = 0, movieDuration = 5000, mediaDuration = 150_000), audio()),
      "edits before the first sample" to mp4Of(video(edits = 6000 to -200_000, movieDuration = 6000), audio()),
      "edits before the first shown sample" to
        mp4Of(video(edits = 10 to 0, movieDuration = 6000).copy(firstOffset = 3000), audio()),
      "no chunk offsets" to
        mp4Of(video(movieDuration = 6000, mediaDuration = 180_000).copy(emptyChunks = true), audio()),
      "only empty edits" to mp4Of(video(edits = 6000 to -1, movieDuration = 6000), audio()),
      "edits from a zero count offset" to
        mp4Of(video(edits = 10 to 0, movieDuration = 6000).copy(firstOffset = 3000, zeroCountOffset = true), audio()),
      "no samples in the first chunk" to
        mp4Of(video(movieDuration = 6000, mediaDuration = 180_000).copy(chunkSamples = 0), audio()),
      "a sample entry the handler does not name" to
        mp4Of(video(entry = "text", movieDuration = 6000, mediaDuration = 180_000), audio()),
      "edits from a frame that is not a key frame" to mp4Of(video(edits = 1500 to 0).copy(firstSync = 2), audio()),
    ).forEach { (name, bytes) -> passes(name, bytes, LoneTrack.Audio) }
  }

  @Test
  fun `sample times with no runs fail the way the plain extractor fails`() {
    val bytes = mp4Of(video(movieDuration = 6000, mediaDuration = 180_000).copy(emptyTimes = true), audio())

    val plain = assertFailsWith<IndexOutOfBoundsException> { Run(bytes, null) }
    assertFailsWith<IndexOutOfBoundsException> { Run(bytes, LoneTrack.Audio) }.message shouldBe plain.message
  }

  @Test
  fun `tables the plain extractor cannot read fail the way it fails`() {
    val media = video(movieDuration = 6000, mediaDuration = 180_000)
    val brokenChild = boxOf("free", ByteArray(0)).copyOf(Int.SIZE_BYTES)
    val rawSound = audio().copy(entry = "sowt", channels = 0, movieDuration = 6000, mediaDuration = 48_000)
    mapOf(
      "sample sizes cut short" to media.copy(shortSizes = true),
      "no chunk runs" to media.copy(chunkRuns = 0),
      "chunk runs that start past the first chunk" to media.copy(firstChunk = 2),
      "a sample time with its top bit set" to media.copy(firstTicks = Int.MIN_VALUE),
      "a malformed box after the media" to media.copy(edits = 2000 to 0, afterMedia = boxOf("meta", brokenChild)),
      "a media timescale of zero" to media.copy(timescale = 0, mediaDuration = 0),
      "compact sizes with a top bit set" to media.copy(compactSizes = true, compactTopBit = true),
    ).mapValues { (_, hidden) -> mp4Of(hidden, audio()) to LoneTrack.Audio }
      .plus("raw sound with no channels" to (mp4Of(video(), rawSound) to LoneTrack.Video))
      .forEach { (name, file) ->
        val (bytes, lone) = file
        val plain = runCatching { Run(bytes, null).seekTo(0) }.exceptionOrNull()
        val narrowed = runCatching { Run(bytes, lone).seekTo(0) }.exceptionOrNull()

        (name to narrowed?.javaClass) shouldBe (name to plain?.javaClass)
        (name to narrowed?.message) shouldBe (name to plain?.message)
        (name to (plain != null)) shouldBe (name to true)
      }
  }

  @Test
  fun `hidden sound whose edits are all empty in length passes through`() {
    val sound = audio(edits = 0 to 160).copy(moreEdits = listOf(0 to 160), movieDuration = 6000)

    passes("zero length edits", mp4Of(video(), sound), LoneTrack.Video)
  }

  @Test
  fun `a file of unknown length cut inside a hidden sample table fails the way the plain extractor fails`() {
    val whole = mp4Of(video(), audio())
    val bytes = whole.copyOf(whole.decodeToString(throwOnInvalidSequence = false).indexOf("stss") - 2)

    val plain = assertFailsWith<IOException> { Run(bytes, null, knownLength = false).seekTo(0) }
    assertFailsWith<IOException> { Run(bytes, LoneTrack.Audio, knownLength = false).seekTo(0) }::class shouldBe
      plain::class
  }

  @Test
  fun `text tracks survive the read that puts the hidden track back`() {
    passes("text first", mp4Of(text(), video()), LoneTrack.Audio)
    passes("text last", mp4Of(audio(), text()), LoneTrack.Video)
  }

  @Test
  fun `a text sample the plain extractor skips does not fail the read that puts the hidden track back`() {
    val bytes = mp4Of(text(sampleBytes = 1), video())
    val plain = Run(bytes, null, subtitles = DefaultSubtitleParserFactory())
    val narrowed = Run(bytes, LoneTrack.Audio, subtitles = DefaultSubtitleParserFactory())
    plain.seekTo(0)
    narrowed.seekTo(0)

    narrowed.announced shouldBe plain.announced
    narrowed.map.durationUs shouldBe plain.map.durationUs
    narrowed.texts().map { it.samples } shouldBe plain.texts().map { it.samples }
  }

  @Test
  fun `a trak nested deeper than any sample table is left alone on a small stack`() {
    val bytes = mp4Of(video(nestedEdits = NESTED_BOXES), audio())
    var failure: Throwable? = null
    val thread = Thread(null, { passes("nested", bytes, LoneTrack.Audio) }, "small stack", SMALL_STACK_BYTES)
    thread.setUncaughtExceptionHandler { _, thrown -> failure = thrown }
    thread.start()
    thread.join()

    failure.shouldBeNull()
  }

  private companion object {
    const val NESTED_BOXES = 1_900
    const val SMALL_STACK_BYTES = 256L * 1024
  }
}
