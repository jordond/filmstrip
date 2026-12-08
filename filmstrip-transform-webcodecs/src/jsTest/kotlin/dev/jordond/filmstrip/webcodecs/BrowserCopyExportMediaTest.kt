package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportEngine
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class BrowserCopyExportMediaTest : BrowserExportCase() {
  @Test
  fun trimKeepsOnlyTheRequestedWindow() =
    runTest {
      val bytes = makeClip(frames = 60, frameRate = FrameRate.of(30)) { index, _ -> Rgb(index * RAMP_STEP, 0, 0) }
      val composition =
        Composition(
          tracks =
            listOf(
              Track(
                listOf(
                  Clip(MediaSource.ofBytes(bytes), trim = TimeRange(TRIM_START, TRIM_END)),
                ),
              ),
            ),
          audio = AudioSpec.Remove,
        )
      val success = exportOf(composition, MediaSink.Uri(""))

      val frames = decodeFrames(outputOf(success))
      withClue("half a second at thirty frames a second is fifteen frames") { frames.size shouldBe 15 }

      val first = frames.first().at(x = 0.5, y = 0.5)
      val expected = Rgb(TRIM_START_FRAME * RAMP_STEP, 0, 0)
      withClue("the export opened on $first, and the source's frame at one second is $expected") {
        first.isNear(expected) shouldBe true
      }
    }

  @Test
  fun aSnappedTrimCopiesFromTheOpeningThePlannerResolved() =
    runTest {
      val bytes = rampClip()
      val composition = snappedComposition(bytes, SNAP_WITHIN)
      val engine = browserEngine()

      val resolved = resolvedClipOf(engine, composition)
      withClue("the plan did not resolve the cut onto a sync sample") { resolved.startsAtKeyFrame shouldBe true }
      withClue("the cut resolved to ${resolved.start}, so the fixture never put the trim between two sync samples") {
        (resolved.start < TRIM_START) shouldBe true
      }

      val plan = planWith(engine, composition)
      withClue("a snapped trim on an untouched clip is meant to copy") { plan.path shouldBe ExportPath.Copy }

      val ramp = rampOf(MediaSource.ofBytes(bytes))
      val frames = decodeFrames(outputOf(exportWith(engine, plan)))
      val openedFrame = ramp.frameOf(frames.first().at(x = 0.5, y = 0.5))
      withClue("the copy opened on frame $openedFrame and the plan resolved the cut to ${resolved.start}") {
        openedFrame shouldBe frameIndexAt(resolved.start)
      }
      val counted =
        engine
          .resolve(composition, ExportSpec())
          .shouldBeInstanceOf<ResolveResult.Resolved>()
          .composition.copyPrefix
          .shouldNotBeNull()
      frames.size shouldBe counted.count
    }

  @Test
  fun aTrimLeftAtTheDefaultToleranceNeitherMovesNorCopies() =
    runTest {
      val bytes = rampClip()
      val composition = snappedComposition(bytes, Duration.ZERO)
      val engine = browserEngine()

      val resolved = resolvedClipOf(engine, composition)
      withClue("the cut moved with no tolerance to move it") { resolved.start shouldBe TRIM_START }
      withClue("the cut was reported as opening on a sync sample") { resolved.startsAtKeyFrame shouldBe false }

      val plan = planWith(engine, composition, ExportSpec(videoRate = VideoRate.Fixed(MEASURING_BITRATE)))
      withClue("a cut off a sync sample is not copyable") { plan.path shouldBe ExportPath.Transcode }
      withClue("the plan blamed ${plan.copyBlockedBy} for re-encoding") {
        (CopyBlocker.TrimNotOnSyncSample in plan.copyBlockedBy) shouldBe true
      }

      val ramp = reencodedRampOf(engine, bytes)
      val frames = decodeFrames(outputOf(exportWith(engine, plan)))
      withClue("the re-encode opened somewhere other than the cut") {
        ramp.frameOf(frames.first().at(x = 0.5, y = 0.5)) shouldBe TRIM_START_FRAME
      }
    }

  @Test
  fun aSnappedTrimSeeksTheAudioTrackWithTheVideoTrack() =
    runTest {
      val bytes =
        makeClipWithAudio(
          frames = SNAPPED_FRAMES,
          frameRate = FrameRate.of(SNAPPED_FRAME_RATE),
          keyFrameSeconds = SNAPPED_KEY_FRAME_SECONDS,
        )
      val composition = snappedComposition(bytes, SNAP_WITHIN)
      val engine = browserEngine()

      val plan = planWith(engine, composition)
      withClue("a snapped trim on an untouched clip is meant to copy") { plan.path shouldBe ExportPath.Copy }

      val output = outputOf(exportWith(engine, plan))
      val audio = withClue("the copy dropped the audio track") { decodeAudio(output).shouldNotBeNull() }
      val frames = decodeFrames(output)
      val videoStartUs = frames.first().timestampUs
      val videoEndUs = frames.last().let { it.timestampUs + it.durationUs }

      withClue("the audio opens at ${audio.startUs}us under video that opens at ${videoStartUs}us") {
        (abs(audio.startUs - videoStartUs) <= TRACK_SKEW_TOLERANCE_US) shouldBe true
      }
      withClue("the audio ends at ${audio.durationUs}us under video that ends at ${videoEndUs}us") {
        (abs(audio.durationUs - videoEndUs) <= TRACK_SKEW_TOLERANCE_US) shouldBe true
      }
    }

  @Test
  fun untouchedExportCopiesPacketsRatherThanReencoding() =
    runTest {
      val bytes = makeClip()
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))))),
          audio = AudioSpec.Keep,
        )
      val success = exportOf(composition, MediaSink.Uri(""), ExportSpec())

      val sourcePackets = readEncodedVideoPackets(MediaSource.ofBytes(bytes))
      val copiedPackets = readEncodedVideoPackets(outputOf(success))

      withClue("the copy carried a different packet count") { copiedPackets.size shouldBe sourcePackets.size }
      sourcePackets.zip(copiedPackets).forEachIndexed { index, (expected, actual) ->
        withClue("packet $index differed between the source and the copy") {
          expected.contentEquals(actual) shouldBe true
        }
      }
    }

  @Test
  fun anUntouchedRotatedClipKeepsItsTurnThroughTheCopy() =
    runTest {
      val bytes = makeCopySource(Container.Mp4, videoCodec = "avc", fullCodecString = "avc1.42001F", rotation = 90)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))))),
          audio = AudioSpec.Keep,
        )
      withClue("the fixture did not store its turn") { storedRotationOf(MediaSource.ofBytes(bytes)) shouldBe 90 }

      val output = outputOf(exportOf(composition, MediaSink.Uri(""), ExportSpec()))

      containerMimeOf(output) shouldBe "video/mp4"
      withClue("the copy dropped the turn the source stored") { storedRotationOf(output) shouldBe 90 }
    }

  @Test
  fun untouchedVp8ExportCopiesPacketsRatherThanReencoding() =
    runTest {
      val bytes = makeClipInCodec("vp8")
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))))),
          audio = AudioSpec.Keep,
        )
      val success = exportOf(composition, MediaSink.Uri(""), ExportSpec())

      val sourcePackets = readEncodedVideoPackets(MediaSource.ofBytes(bytes))
      val copiedPackets = readEncodedVideoPackets(outputOf(success))

      withClue("a source mp4 cannot carry VP8, so the copy is written as webm") {
        containerMimeOf(outputOf(success)) shouldBe "video/webm"
      }
      withClue("the copy carried a different packet count") { copiedPackets.size shouldBe sourcePackets.size }
      sourcePackets.zip(copiedPackets).forEachIndexed { index, (expected, actual) ->
        withClue("packet $index differed between the source and the copy") {
          expected.contentEquals(actual) shouldBe true
        }
      }
    }

  @Test
  fun untouchedAv1ExportCopiesPacketsRatherThanReencoding() =
    runTest {
      val bytes = makeClipInCodec("av1")
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))))),
          audio = AudioSpec.Keep,
        )
      val success = exportOf(composition, MediaSink.Uri(""), ExportSpec())

      val sourcePackets = readEncodedVideoPackets(MediaSource.ofBytes(bytes))
      val copiedPackets = readEncodedVideoPackets(outputOf(success))

      withClue("the copy carried a different packet count") { copiedPackets.size shouldBe sourcePackets.size }
      sourcePackets.zip(copiedPackets).forEachIndexed { index, (expected, actual) ->
        withClue("packet $index differed between the source and the copy") {
          expected.contentEquals(actual) shouldBe true
        }
      }
    }

  @Test
  fun untouchedExportCarriesAudioThrough() =
    runTest {
      val bytes = makeClipWithAudio()
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))))),
          audio = AudioSpec.Keep,
        )
      val success = exportOf(composition, MediaSink.Uri(""), ExportSpec())

      val audio =
        withClue("the copy produced no readable audio track") {
          decodeAudio(outputOf(success)).shouldNotBeNull()
        }
      withClue("the copy's audio track decoded no samples") { (audio.sampleCount > 0) shouldBe true }
      withClue("the copy's audio track had no duration") { (audio.durationUs > 0) shouldBe true }
    }

  private suspend fun rampClip(): ByteArray =
    makeClip(
      frames = SNAPPED_FRAMES,
      frameRate = FrameRate.of(SNAPPED_FRAME_RATE),
      keyFrameSeconds = SNAPPED_KEY_FRAME_SECONDS,
    ) { index, _ ->
      Rgb(index * RAMP_STEP, 0, 0)
    }

  private fun snappedComposition(
    bytes: ByteArray,
    snapWithin: Duration,
  ): Composition =
    Composition(
      tracks =
        listOf(
          Track(
            listOf(
              Clip(MediaSource.ofBytes(bytes), trim = TimeRange(TRIM_START, TRIM_END), snapWithin = snapWithin),
            ),
          ),
        ),
      audio = AudioSpec.Keep,
    )

  private suspend fun resolvedClipOf(
    engine: BrowserExportEngine,
    composition: Composition,
  ): ResolvedClip =
    engine
      .resolve(composition, ExportSpec())
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition.tracks
      .first()
      .clips
      .single()

  private fun frameIndexAt(at: Duration): Int = (at.toDouble(DurationUnit.SECONDS) * SNAPPED_FRAME_RATE).roundToInt()

  private suspend fun reencodedRampOf(
    engine: BrowserExportEngine,
    bytes: ByteArray,
  ): Ramp {
    val spec = ExportSpec(videoRate = VideoRate.Fixed(MEASURING_BITRATE), frameRate = FrameRate.of(SNAPPED_FRAME_RATE))
    val plan = planWith(engine, compositionOf(MediaSource.ofBytes(bytes)), spec)
    withClue("the reference ramp was meant to be re-encoded") { plan.path shouldBe ExportPath.Transcode }
    return rampOf(outputOf(exportWith(engine, plan)))
  }

  private suspend fun rampOf(source: MediaSource): Ramp = Ramp(decodeFrames(source).map { it.at(x = 0.5, y = 0.5).red })

  private companion object {
    val SNAP_WITHIN = 1.seconds

    const val SNAPPED_FRAMES = 60
    const val SNAPPED_FRAME_RATE = 30
    const val SNAPPED_KEY_FRAME_SECONDS = 0.75

    class Ramp(
      private val reds: List<Int>,
    ) {
      fun frameOf(color: Rgb): Int = reds.indices.minBy { abs(reds[it] - color.red) }
    }
  }
}
