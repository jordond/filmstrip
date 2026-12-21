package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.fileExtension
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.transform.internal.negotiation.pickCarrying
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.interop.BROWSER_CONTAINERS
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

class BrowserAudioExportMediaTest : BrowserExportCase() {
  @Test
  fun aTranscodedExportCarriesAudibleAudio() =
    runTest {
      val bytes = makeClipWithAudio(frames = 60, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks =
            listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes), trim = TimeRange(TRIM_START, TRIM_END))))),
          audio = AudioSpec.Keep,
        )
      val spec = autoAudioSpec()
      val success = exportOf(composition, MediaSink.Uri(""), spec)

      shouldCarryAudioIn(success, plannedAudioOf(composition, spec))
      val audio =
        withClue("the export produced no readable audio track") {
          decodeAudio(outputOf(success)).shouldNotBeNull()
        }
      withClue("the export's audio track had no duration") { (audio.durationUs > 0) shouldBe true }
      withClue("the export's audio peaked at ${audio.peakAmplitude}, expected an audible tone") {
        (audio.peakAmplitude > SILENCE_THRESHOLD) shouldBe true
      }
    }

  @Test
  fun aMusicBedOnASecondAudioOnlyTrackReachesTheOutput() =
    runTest {
      val video = makeClip(frames = 30, frameRate = FrameRate.of(30))
      val bed = makeClipWithAudio(frames = 30, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(MediaSource.ofBytes(video)))),
              Track(listOf(Clip(MediaSource.ofBytes(bed))), content = TrackContent.Audio),
            ),
          audio = AudioSpec.Keep,
        )
      val spec = autoAudioSpec()
      val success = exportOf(composition, MediaSink.Uri(""), spec)

      shouldCarryAudioIn(success, plannedAudioOf(composition, spec))
      val audio =
        withClue("the export produced no readable audio track") {
          decodeAudio(outputOf(success)).shouldNotBeNull()
        }
      withClue("the bed's tone did not reach the output, peak was ${audio.peakAmplitude}") {
        (audio.peakAmplitude > SILENCE_THRESHOLD) shouldBe true
      }
    }

  @Test
  fun aMutedClipEncodesSilence() =
    runTest {
      val bytes = makeClipWithAudio(frames = 30, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes)).withAudio(AudioLevel.Mute)))),
          audio = AudioSpec.Keep,
        )
      val spec = autoAudioSpec()
      val success = exportOf(composition, MediaSink.Uri(""), spec)

      shouldCarryAudioIn(success, plannedAudioOf(composition, spec))
      val audio =
        withClue("the export produced no readable audio track") {
          decodeAudio(outputOf(success)).shouldNotBeNull()
        }
      withClue("a muted clip's export peaked at ${audio.peakAmplitude}, expected silence") {
        (audio.peakAmplitude < SILENCE_THRESHOLD) shouldBe true
      }
    }

  @Test
  fun anAudioOnlyExportWritesNoVideoTrack() =
    runTest {
      val success = exportOf(audioOnlyComposition(), MediaSink.Uri(""), autoAudioSpec())

      withClue("an audio-only export wrote a video track") { hasVideoTrack(outputOf(success)) shouldBe false }
    }

  @Test
  fun anAudioOnlyExportCarriesAudibleAudio() =
    runTest {
      val spec = autoAudioSpec()
      val success = exportOf(audioOnlyComposition(), MediaSink.Uri(""), spec)

      shouldCarryAudioIn(success, plannedAudioOf(audioOnlyComposition(), spec))
      val audio =
        withClue("the export produced no readable audio track") {
          decodeAudio(outputOf(success)).shouldNotBeNull()
        }
      withClue("the export's audio track decoded no samples") { (audio.sampleCount > 0) shouldBe true }
      withClue("the export's audio peaked at ${audio.peakAmplitude}, expected an audible tone") {
        (audio.peakAmplitude > SILENCE_THRESHOLD) shouldBe true
      }
    }

  @Test
  fun anAudioOnlyExportReportsAnAudioTrackAndNoVideoOne() =
    runTest {
      val success = exportOf(audioOnlyComposition(), MediaSink.Uri(""), autoAudioSpec())

      withClue("an audio-only export reported a video track") { success.info.video.shouldBeNull() }
      val audio = withClue("an audio-only export reported no audio track") { success.info.audio.shouldNotBeNull() }
      withClue("the reported track ran at ${audio.sampleRate} hertz") { (audio.sampleRate > 0) shouldBe true }
      withClue("the reported track carried ${audio.channelCount} channels") { (audio.channelCount > 0) shouldBe true }

      val drift = (success.info.duration - AUDIO_ONLY_DURATION).absoluteValue
      withClue("the export ran ${success.info.duration}, the composition runs 1s") {
        (drift < DURATION_TOLERANCE) shouldBe true
      }
    }

  @Test
  fun anExportCarryingBothTracksReportsBothOfThem() =
    runTest {
      val bytes = makeClipWithAudio(frames = 30, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))))),
          audio = AudioSpec.Keep,
        )
      val success = exportOf(composition, MediaSink.Uri(""), autoAudioSpec())

      withClue("an export carrying both tracks reported no video track") { success.info.video.shouldNotBeNull() }
      val audio =
        withClue("an export carrying both tracks reported no audio track") {
          success.info.audio.shouldNotBeNull()
        }
      withClue("the reported track ran at ${audio.sampleRate} hertz") { (audio.sampleRate > 0) shouldBe true }
      withClue("the reported track carried ${audio.channelCount} channels") { (audio.channelCount > 0) shouldBe true }
    }

  @Test
  fun anExportWithAudioOutlastingItsVideoReportsTheDurationAProbeOfTheFileReads() =
    runTest {
      val bytes = makeClipWithAudio(frames = 60, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(MediaSource.ofBytes(bytes), TimeRange(500.milliseconds, 1500.milliseconds)))),
            ),
          audio = AudioSpec.Keep,
        )
      val success = exportOf(composition, MediaSink.Uri(""), autoAudioSpec())
      val output = outputOf(success)
      val lastFrame = decodeFrames(output).last()

      val probed = BrowserProber().probe(output).shouldBeInstanceOf<ProbeResult.Success>().info
      (probed.duration.toDouble(DurationUnit.MICROSECONDS) > lastFrame.timestampUs + lastFrame.durationUs) shouldBe true
      success.info.duration shouldBe probed.duration
      success.info.video
        .shouldNotBeNull()
        .colorSpace shouldBe ColorSpace.Bt709
    }

  @Test
  fun anAudioOnlyExportLandsUnderItsContainersExtension() =
    runTest {
      val spec = autoAudioSpec()
      val success = exportOf(audioOnlyComposition(), MediaSink.Temporary, spec)

      val extension =
        pickCarrying(
          BROWSER_CONTAINERS,
          null,
          plannedAudioOf(audioOnlyComposition(), spec),
          hdr = false,
        ).fileExtension(audioOnly = true)
      val output = success.output.shouldBeInstanceOf<MediaOutput.Download>()
      withClue("an audio-only export resolved to ${output.fileName}") {
        output.fileName.endsWith(".$extension") shouldBe
          true
      }
    }

  @Test
  fun anAacAskOnABrowserWithOnlyOpusFallsBackAndWritesOpus() =
    runTest {
      val engine = opusOnlyEngine()
      val bytes = makeClipWithAudio(frames = 60, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks =
            listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes), trim = TimeRange(TRIM_START, TRIM_END))))),
          audio = AudioSpec.Keep,
        )

      val verdict =
        engine
          .plan(composition, ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.Aac))
          .shouldBeInstanceOf<Verdict.Degraded>()
      val fallback = verdict.adjustments.single()
      fallback.kind shouldBe AdjustmentKind.CodecFallback
      fallback.resolved shouldBe AudioCodec.Opus.toString()
      val success = engine.export(verdict.plan, MediaSink.Uri("")).toList().filterIsInstance<ExportStatus.Success>()

      shouldCarryAudioIn(success.single(), AudioCodec.Opus)
      val audio =
        withClue("the export produced no readable audio track") {
          decodeAudio(outputOf(success.single())).shouldNotBeNull()
        }
      withClue("the export's audio peaked at ${audio.peakAmplitude}, expected an audible tone") {
        (audio.peakAmplitude > SILENCE_THRESHOLD) shouldBe true
      }
    }

  @Test
  fun anAudioOnlyExportOnABrowserWithOnlyOpusLandsAsWebm() =
    runTest {
      val engine = opusOnlyEngine()
      val plan = engine.plan(audioOnlyComposition(), autoAudioSpec()).shouldBeInstanceOf<Verdict.Capable>().plan

      val success =
        engine
          .export(plan, MediaSink.Temporary)
          .toList()
          .filterIsInstance<ExportStatus.Success>()
          .single()

      plan.output.audioCodec shouldBe AudioCodec.Opus
      val extension =
        pickCarrying(
          BROWSER_CONTAINERS,
          null,
          AudioCodec.Opus,
          hdr = false,
        ).fileExtension(audioOnly = true)
      val output = success.output.shouldBeInstanceOf<MediaOutput.Download>()
      withClue("an audio-only Opus export resolved to ${output.fileName}") {
        output.fileName.endsWith(".$extension") shouldBe true
      }
      shouldCarryAudioIn(success, AudioCodec.Opus)
    }

  @Test
  fun anOpusExportOfAFortyFourOneSourceIsWrittenAtFortyEightKilohertz() =
    runTest {
      val engine = opusOnlyEngine()
      val bytes = makeClipWithAudio(frames = 30, frameRate = FrameRate.of(30), sampleRate = 44_100)
      val composition =
        Composition(tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))))), audio = AudioSpec.Keep)
      val plan = engine.plan(composition, autoAudioSpec()).shouldBeInstanceOf<Verdict.Capable>().plan

      val success =
        engine
          .export(plan, MediaSink.Uri(""))
          .toList()
          .filterIsInstance<ExportStatus.Success>()
          .single()

      plan.output.audioFormat
        .shouldNotBeNull()
        .sampleRate shouldBe 48_000
      decodeAudioSamples(outputOf(success)).sampleRate shouldBe 48_000
    }

  private suspend fun audioOnlyComposition(): Composition {
    val bytes = makeClipWithAudio(frames = 30, frameRate = FrameRate.of(30))
    return Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes))))),
      audio = AudioSpec.AudioOnly,
    )
  }

  private companion object {
    val DURATION_TOLERANCE = 250.milliseconds
  }
}
