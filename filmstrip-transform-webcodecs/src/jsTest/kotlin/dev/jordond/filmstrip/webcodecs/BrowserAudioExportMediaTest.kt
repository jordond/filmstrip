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
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.interop.containerFor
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

/**
 * Exports read for the sound they carry: transcoded and muted audio, audio only files, and the codec and
 * container a browser's encoders leave.
 */
class BrowserAudioExportMediaTest : BrowserExportCase() {
  // A trim forces the encode path rather than a copy, which is the one path that decodes, mixes and
  // re-encodes audio rather than carrying compressed packets across untouched.
  @Test
  fun aTranscodedExportCarriesAudibleAudio() =
    runTest {
      val bytes = makeClipWithAudio(frames = 60, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks =
            listOf(Track(listOf(Clip(MediaSource.Bytes(bytes), trim = TimeRange(TRIM_START, TRIM_END))))),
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

  // The second-track refusal covers a video-carrying track only, which is what lets a bed reach
  // the mix at all.
  @Test
  fun aMusicBedOnASecondAudioOnlyTrackReachesTheOutput() =
    runTest {
      val video = makeClip(frames = 30, frameRate = FrameRate.of(30))
      val bed = makeClipWithAudio(frames = 30, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(MediaSource.Bytes(video)))),
              Track(listOf(Clip(MediaSource.Bytes(bed))), content = TrackContent.Audio),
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

  // Proves ResolvedClip.gain reaches the mix end to end, rather than only in BrowserAudioMixTest's
  // isolated graph.
  @Test
  fun aMutedClipEncodesSilence() =
    runTest {
      val bytes = makeClipWithAudio(frames = 30, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.Bytes(bytes)).withAudio(AudioLevel.Mute)))),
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

  // AudioSpec.AudioOnly asks for a file with an audio track and no video track, so the video
  // pipeline never runs and nothing writes a video track to the output.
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

  // The mirror of the audio-only case. A render that writes video writes the mix into the same
  // file, so the info has to name both tracks rather than only the one the path is named after.
  @Test
  fun anExportCarryingBothTracksReportsBothOfThem() =
    runTest {
      val bytes = makeClipWithAudio(frames = 30, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.Bytes(bytes))))),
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

  // A trim from the middle of the clip, cut so its audio runs on past the last video sample.
  @Test
  fun anExportWithAudioOutlastingItsVideoReportsTheDurationAProbeOfTheFileReads() =
    runTest {
      val bytes = makeClipWithAudio(frames = 60, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(MediaSource.Bytes(bytes), TimeRange(500.milliseconds, 1500.milliseconds)))),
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

      val extension = containerFor(null, plannedAudioOf(audioOnlyComposition(), spec)).fileExtension(audioOnly = true)
      val output = success.output.shouldBeInstanceOf<MediaOutput.Download>()
      withClue("an audio-only export resolved to ${output.fileName}") {
        output.fileName.endsWith(".$extension") shouldBe
          true
      }
    }

  // Asking for AAC on a browser without it is what a Linux runner does, so this is that path run where AAC exists.
  @Test
  fun anAacAskOnABrowserWithOnlyOpusFallsBackAndWritesOpus() =
    runTest {
      val engine = opusOnlyEngine()
      val bytes = makeClipWithAudio(frames = 60, frameRate = FrameRate.of(30))
      val composition =
        Composition(
          tracks =
            listOf(Track(listOf(Clip(MediaSource.Bytes(bytes), trim = TimeRange(TRIM_START, TRIM_END))))),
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
      val extension = containerFor(null, AudioCodec.Opus).fileExtension(audioOnly = true)
      val output = success.output.shouldBeInstanceOf<MediaOutput.Download>()
      withClue("an audio-only Opus export resolved to ${output.fileName}") {
        output.fileName.endsWith(".$extension") shouldBe true
      }
      shouldCarryAudioIn(success, AudioCodec.Opus)
    }

  // Opus codes at 48 kHz only, so a 44.1 kHz source has to come out at 48 kHz rather than at its own rate.
  @Test
  fun anOpusExportOfAFortyFourOneSourceIsWrittenAtFortyEightKilohertz() =
    runTest {
      val engine = opusOnlyEngine()
      val bytes = makeClipWithAudio(frames = 30, frameRate = FrameRate.of(30), sampleRate = 44_100)
      val composition =
        Composition(tracks = listOf(Track(listOf(Clip(MediaSource.Bytes(bytes))))), audio = AudioSpec.Keep)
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

  /**
   * One second of video with a tone under it, asked for as audio and nothing else.
   */
  private suspend fun audioOnlyComposition(): Composition {
    val bytes = makeClipWithAudio(frames = 30, frameRate = FrameRate.of(30))
    return Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.Bytes(bytes))))),
      audio = AudioSpec.AudioOnly,
    )
  }

  private companion object {
    // An audio encoder pads the last frame out to its own block size, so the file runs a little past
    // the composition however exact the mix was.
    val DURATION_TOLERANCE = 250.milliseconds
  }
}
