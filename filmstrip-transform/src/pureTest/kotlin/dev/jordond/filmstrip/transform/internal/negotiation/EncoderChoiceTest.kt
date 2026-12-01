package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.geometry.frameWithin
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.DEFAULT_HDR_LADDER
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import dev.jordond.filmstrip.transform.internal.encode.resolveAudioBitrate
import dev.jordond.filmstrip.transform.internal.geometry.MeasuredFrame
import dev.jordond.filmstrip.transform.internal.refusal
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.shouldBeRefusedFor
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

/**
 * The codecs, audio format, frame rate, HDR handling and frame an export settles on against what the device encodes.
 */
class EncoderChoiceTest {
  private val fixture = PlannerFixture()

  @Test
  fun `Auto takes the first rung of the ladder the device encodes and concedes nothing`() {
    val device = fixture.device(video = listOf(fixture.encoder(VideoCodec.Hevc)))

    val choice = resolveVideoCodec(ExportSpec(), device, false, LADDER, DEFAULT_HDR_LADDER).shouldNotBeNull()

    choice.codec shouldBe VideoCodec.Hevc
    choice.fallback.shouldBeNull()
  }

  @Test
  fun `an asked codec the device encodes is kept ahead of the ladder`() {
    val choice =
      resolveVideoCodec(
        ExportSpec(videoCodec = VideoCodec.Hevc),
        fixture.device(),
        false,
        LADDER,
        DEFAULT_HDR_LADDER,
      ).shouldNotBeNull()

    choice.codec shouldBe VideoCodec.Hevc
    choice.fallback.shouldBeNull()
  }

  @Test
  fun `an asked codec the device lacks falls down the ladder and is refused strictly by name`() {
    val device = fixture.device(video = listOf(fixture.encoder(VideoCodec.Hevc)))

    val choice =
      resolveVideoCodec(
        ExportSpec(videoCodec = VideoCodec.Av1),
        device,
        false,
        LADDER,
        DEFAULT_HDR_LADDER,
      ).shouldNotBeNull()

    val message = "This device has no encoder for Av1, so Hevc is used instead."
    choice.codec shouldBe VideoCodec.Hevc
    val fallback = choice.fallback.shouldNotBeNull()
    fallback.adjustment shouldBe Adjustment(AdjustmentKind.CodecFallback, "Av1", "Hevc", message)
    val refusal = fallback.strictRefusal.shouldBeInstanceOf<FilmstripError.NoEncoder>()
    refusal.codec shouldBe VideoCodec.Av1
    refusal.message shouldBe message
  }

  @Test
  fun `a kept grade chooses from the HDR ladder whatever was asked`() {
    val choice =
      resolveVideoCodec(
        ExportSpec(videoCodec = VideoCodec.H264),
        fixture.device(),
        true,
        LADDER,
        DEFAULT_HDR_LADDER,
      ).shouldNotBeNull()

    choice.codec shouldBe DEFAULT_HDR_LADDER.first()
    choice.fallback
      .shouldNotBeNull()
      .adjustment.message shouldBe
      "Keeping the HDR grade needs a 10-bit encoder, so ${DEFAULT_HDR_LADDER.first()} is used instead."
  }

  @Test
  fun `no codec is chosen when the device encodes nothing the ladder tries`() {
    val h264Only = fixture.device(video = listOf(fixture.encoder(VideoCodec.H264)))

    resolveVideoCodec(
      ExportSpec(),
      fixture.device(video = emptyList()),
      false,
      LADDER,
      DEFAULT_HDR_LADDER,
    ).shouldBeNull()
    resolveVideoCodec(ExportSpec(), h264Only, true, LADDER, DEFAULT_HDR_LADDER).shouldBeNull()
  }

  @Test
  fun `silent output carries no audio codec whatever was asked`() {
    val choice = resolveAudioCodec(ExportSpec(audioCodec = AudioCodec.Aac), fixture.device(), silent = true)

    choice.codec shouldBe AudioCodec.None
    choice.fallback.shouldBeNull()
  }

  @Test
  fun `Auto and a supported codec take an audio encoder without conceding`() {
    val device = fixture.device(audio = listOf(OPUS, AAC))

    resolveAudioCodec(ExportSpec(), device, silent = false).codec shouldBe AudioCodec.Opus
    resolveAudioCodec(ExportSpec(audioCodec = AudioCodec.Aac), device, silent = false).codec shouldBe AudioCodec.Aac
    resolveAudioCodec(ExportSpec(audioCodec = AudioCodec.Aac), device, silent = false).fallback.shouldBeNull()
  }

  @Test
  fun `an audio codec the device lacks falls to its first encoder and is refused strictly`() {
    val choice = resolveAudioCodec(ExportSpec(audioCodec = AudioCodec.Flac), fixture.device(), silent = false)

    val message = "This device has no Flac encoder, so Aac is used instead."
    choice.codec shouldBe AudioCodec.Aac
    val fallback = choice.fallback.shouldNotBeNull()
    fallback.adjustment shouldBe Adjustment(AdjustmentKind.CodecFallback, "Flac", "Aac", message)
    fallback.strictRefusal
      .shouldBeRefusedFor(
        CompositionProblem.StrictRefused(AdjustmentKind.CodecFallback),
      ).message shouldBe
      message
  }

  @Test
  fun `a device with no audio encoder drops the audio and is refused strictly`() {
    val choice = resolveAudioCodec(ExportSpec(audioCodec = AudioCodec.Aac), fixture.device(audio = emptyList()), false)

    val message = "This device has no audio encoder, so the export is written without audio."
    choice.codec shouldBe AudioCodec.None
    val dropped = choice.fallback.shouldNotBeNull()
    dropped.adjustment shouldBe Adjustment(AdjustmentKind.AudioDropped, "Aac", "None", message)
    dropped.strictRefusal
      .shouldBeRefusedFor(
        CompositionProblem.StrictRefused(AdjustmentKind.AudioDropped),
      ).message shouldBe
      message
  }

  @Test
  fun `a copy with no audio encoder drops nothing`() {
    val choice = resolveAudioCodec(ExportSpec(), fixture.device(audio = emptyList()), silent = false, copied = true)

    choice.codec shouldBe AudioCodec.None
    choice.fallback.shouldBeNull()
  }

  @Test
  fun `a codec the container does not carry falls to the next encoder it does`() {
    val device = fixture.device(audio = listOf(AAC, OPUS))
    val opusOnly = { codec: AudioCodec -> codec == AudioCodec.Opus }

    val auto = resolveAudioCodec(ExportSpec(), device, silent = false, carried = opusOnly)
    val aac = resolveAudioCodec(ExportSpec(audioCodec = AudioCodec.Aac), device, silent = false, carried = opusOnly)

    auto.codec shouldBe AudioCodec.Opus
    auto.fallback.shouldBeNull()
    val message = "This export's container does not carry Aac, so Opus is used instead."
    aac.fallback.shouldNotBeNull().adjustment shouldBe Adjustment(AdjustmentKind.CodecFallback, "Aac", "Opus", message)
  }

  @Test
  fun `a container that carries none of the device's codecs drops the audio`() {
    val choice = resolveAudioCodec(ExportSpec(), fixture.device(audio = listOf(AAC)), false, carried = { false })

    choice.codec shouldBe AudioCodec.None
    choice.fallback
      .shouldNotBeNull()
      .adjustment.kind shouldBe AdjustmentKind.AudioDropped
  }

  // The webm file a VP9 export writes takes Opus only, and this device encodes AAC alone.
  @Test
  fun `a container that drops the audio is named with the video codec that chose it`() {
    val vp9 = listOf(VideoCodec.Vp9)
    val planner =
      fixture.planner(
        ladder = vp9,
        containers =
          ContainerSupport(
            writes = setOf(Container.Mp4, Container.WebM),
            copies = setOf(Container.Mp4),
            pick = { video, _, _ -> if (video == VideoCodec.Vp9) Container.WebM else Container.Mp4 },
          ),
      )
    val edit = composition(fixture.clip(audioRate = 48_000))
    val device = fixture.device(video = listOf(fixture.encoder(VideoCodec.Vp9)))

    val verdict =
      planner
        .negotiate(edit, Ask(ExportSpec(videoCodec = VideoCodec.Vp9), device, fixture.infos(edit)))
        .verdict
        .shouldBeInstanceOf<Verdict.Degraded>()

    val message =
      "The webm file this Vp9 export writes carries no codec this device encodes audio with, so the export is " +
        "written without audio."
    verdict.adjustments.single() shouldBe Adjustment(AdjustmentKind.AudioDropped, "Auto", "None", message)
  }

  @Test
  fun `muted audio a device cannot encode is left out without a drop`() {
    val spec = ExportSpec(audioCodec = AudioCodec.Aac)
    val noEncoder = resolveAudioCodec(spec, fixture.device(audio = emptyList()), silent = false, audible = false)
    val noneCarried =
      resolveAudioCodec(spec, fixture.device(), silent = false, audible = false, carried = { false })

    for (choice in listOf(noEncoder, noneCarried)) {
      choice.codec shouldBe AudioCodec.None
      choice.fallback.shouldBeNull()
    }
  }

  @Test
  fun `a device with no audio encoder reports nothing for a silent output`() {
    val choice = resolveAudioCodec(ExportSpec(), fixture.device(audio = emptyList()), silent = true)

    choice.codec shouldBe AudioCodec.None
    choice.fallback.shouldBeNull()
  }

  @Test
  fun `a graded negotiation with no encoder at all keeps the asked codec and reports nothing`() {
    val device = fixture.device(video = emptyList(), audio = emptyList())

    val named = resolveAudioCodec(ExportSpec(audioCodec = AudioCodec.Aac), device, silent = false, graded = true)
    val silent = resolveAudioCodec(ExportSpec(audioCodec = AudioCodec.Aac), device, silent = true, graded = true)

    named.codec shouldBe AudioCodec.Aac
    named.fallback.shouldBeNull()
    silent.codec shouldBe AudioCodec.None
    resolveAudioCodec(ExportSpec(), device, silent = false, graded = true).codec shouldBe AudioCodec.Auto
  }

  // An export runs here and writes no audio, and the preview reads what it writes.
  @Test
  fun `a device with a video encoder and no audio encoder drops the audio with or without a grade`() {
    val device = fixture.device(audio = emptyList())

    for (graded in listOf(true, false)) {
      val choice = resolveAudioCodec(ExportSpec(audioCodec = AudioCodec.Aac), device, silent = false, graded = graded)

      choice.codec shouldBe AudioCodec.None
      choice.fallback
        .shouldNotBeNull()
        .adjustment.kind shouldBe AdjustmentKind.AudioDropped
    }
  }

  @Test
  fun `a listed audio encoder that lacks the asked codec falls back the same with or without a grade`() {
    val alac = listOf(AudioEncoderCapability(AudioCodec.Alac, listOf(48_000), 2))
    val spec = ExportSpec(audioCodec = AudioCodec.Aac)

    for (device in listOf(fixture.device(audio = alac), fixture.device(video = emptyList(), audio = alac))) {
      val graded = resolveAudioCodec(spec, device, silent = false, graded = true)
      val exported = resolveAudioCodec(spec, device, silent = false, graded = false)

      graded.codec shouldBe AudioCodec.Alac
      exported.codec shouldBe AudioCodec.Alac
      graded.fallback
        .shouldNotBeNull()
        .adjustment.kind shouldBe AdjustmentKind.CodecFallback
      graded.fallback.adjustment shouldBe exported.fallback?.adjustment
    }
  }

  @Test
  fun `the first clip with audio proposes the rate and an encoder that lists it keeps it`() {
    val tracks = tracksOf(fixture.clip(), fixture.clip(audioRate = 48_000), fixture.clip(audioRate = 32_000))

    audioFormat(tracks, aac(listOf(32_000, 48_000), 2)) shouldBe AudioFormat(48_000, 2)
  }

  // Both rates sit off the list, one nearer the rate below and one nearer the rate above.
  @Test
  fun `a rate the encoder does not list snaps to the nearest one it does`() {
    val rates = listOf(32_000, 44_100, 48_000)

    audioFormat(tracksOf(fixture.clip(audioRate = 37_800)), aac(rates, 2)).sampleRate shouldBe 32_000
    audioFormat(tracksOf(fixture.clip(audioRate = 40_000)), aac(rates, 2)).sampleRate shouldBe 44_100
  }

  @Test
  fun `an encoder that lists no rates is handed the source's own`() {
    val tracks = tracksOf(fixture.clip(audioRate = 37_800))

    audioFormat(tracks, aac(emptyList(), 2)) shouldBe AudioFormat(37_800, 2)
    audioFormat(tracks, null) shouldBe AudioFormat(37_800, 2)
  }

  @Test
  fun `stereo is held under the encoder's channel count and a count it does not give is ignored`() {
    val tracks = tracksOf(fixture.clip(audioRate = 48_000))

    audioFormat(tracks, aac(listOf(48_000), 1)).channelCount shouldBe 1
    audioFormat(tracks, aac(listOf(48_000), 6)).channelCount shouldBe 2
    audioFormat(tracks, aac(listOf(48_000), 0)).channelCount shouldBe 2
  }

  @Test
  fun `tracks with no audio at all fall back to 44_1 kHz`() {
    audioFormat(tracksOf(fixture.clip()), null) shouldBe AudioFormat(44_100, 2)
  }

  @Test
  fun `the asked rate wins then the source's own rate and the encoder's ceiling holds either`() {
    resolveFrameRate(ExportSpec(frameRate = FrameRate.of(24)), FrameRate.ntsc(60), null) shouldBe FrameRate.of(24)
    resolveFrameRate(ExportSpec(), FrameRate.ntsc(30), null) shouldBe FrameRate.ntsc(30)
    resolveFrameRate(ExportSpec(), FrameRate.ntsc(60), 60) shouldBe FrameRate.ntsc(60)
    resolveFrameRate(ExportSpec(), FrameRate.of(2997, 100), null) shouldBe FrameRate.ntsc(30)
    resolveFrameRate(ExportSpec(), FrameRate.of(1, 3), null) shouldBe FrameRate.of(30)
    resolveFrameRate(ExportSpec(), null, null) shouldBe FrameRate.of(30)
    resolveFrameRate(ExportSpec(), FrameRate.ntsc(60), 48) shouldBe FrameRate.of(48)
    resolveFrameRate(ExportSpec(frameRate = FrameRate.of(120)), null, 60) shouldBe FrameRate.of(60)
    resolveFrameRate(ExportSpec(frameRate = FrameRate.of(120)), null, 0) shouldBe FrameRate.of(120)
  }

  @Test
  fun `an SDR source keeps its grade whatever the mode and whatever the device`() {
    for (mode in HdrMode.entries) {
      resolveHdr(mode, false, gradesAgree = false, false, canToneMap = false, copyKeepsHdr = false) shouldBe
        ResolvedHdr.Keep
    }
  }

  @Test
  fun `an effect that needs SDR leaves nothing to keep a grade with`() {
    resolveHdr(HdrMode.Auto, true, true, true, canToneMap = true, copyKeepsHdr = true, needsSdr = true) shouldBe
      ResolvedHdr.ToneMap
    resolveHdr(HdrMode.ToneMapToSdr, true, true, true, canToneMap = true, copyKeepsHdr = true, needsSdr = true) shouldBe
      ResolvedHdr.ToneMap
    resolveHdr(
      HdrMode.KeepHdr,
      true,
      true,
      true,
      canToneMap = true,
      copyKeepsHdr = true,
      needsSdr = true,
    ).shouldBeNull()
    resolveHdr(HdrMode.Auto, true, true, true, canToneMap = false, copyKeepsHdr = true, needsSdr = true).shouldBeNull()
    resolveHdr(HdrMode.KeepHdr, false, true, true, canToneMap = true, copyKeepsHdr = true, needsSdr = true) shouldBe
      ResolvedHdr.Keep
  }

  @Test
  fun `an HDR grade is kept by an encoder or a copy only while every source agrees on it`() {
    resolveHdr(HdrMode.Auto, true, true, deviceEncodesHdr = true, true, copyKeepsHdr = false) shouldBe ResolvedHdr.Keep
    resolveHdr(HdrMode.Auto, true, true, deviceEncodesHdr = false, true, copyKeepsHdr = true) shouldBe ResolvedHdr.Keep
    resolveHdr(HdrMode.Auto, true, gradesAgree = false, true, true, true) shouldBe ResolvedHdr.ToneMap
    resolveHdr(HdrMode.KeepHdr, true, gradesAgree = false, true, true, true).shouldBeNull()
    resolveHdr(HdrMode.KeepHdr, true, true, deviceEncodesHdr = false, true, copyKeepsHdr = false).shouldBeNull()
  }

  @Test
  fun `a tone map needs the engine to do one and an explicit one is never kept`() {
    resolveHdr(HdrMode.ToneMapToSdr, true, true, true, canToneMap = true, copyKeepsHdr = true) shouldBe
      ResolvedHdr.ToneMap
    resolveHdr(HdrMode.ToneMapToSdr, true, true, true, canToneMap = false, copyKeepsHdr = true).shouldBeNull()
    resolveHdr(HdrMode.Auto, true, gradesAgree = false, true, canToneMap = false, copyKeepsHdr = true).shouldBeNull()
  }

  @Test
  fun `a frame over the ceiling fits inside it the way frameWithin does before aligning`() {
    val max = Size(1920, 1080)
    val source = Size(4000, 3000)
    val within = frameWithin(source, max)

    MeasuredFrame(source).fittedTo(max, 16).height shouldBe within.height - within.height % 16
    MeasuredFrame(source).fittedTo(max, 2) shouldBe within
  }

  // Rounding 1080 to the nearest multiple of 16 is 1088, past the maximum the frame already sat on.
  @Test
  fun `the height rounds down to the alignment so a frame on the maximum stays inside it`() {
    MeasuredFrame(Size(1920, 1080)).fittedTo(Size(1920, 1080), 16) shouldBe Size(1904, 1072)
    MeasuredFrame(Size(1000, 600)).fittedTo(null, 16) shouldBe Size(992, 592)
  }

  // Each row is the exact width for the height, and the aligned frame nearest to it.
  @Test
  fun `the width follows the aspect to the nearest multiple of the alignment`() {
    MeasuredFrame(Size(68, 51), 4f / 3).fittedTo(null, 2) shouldBe Size(66, 50)
    MeasuredFrame(Size(333, 250), 4f / 3).fittedTo(null, 2) shouldBe Size(334, 250)
    MeasuredFrame(Size(290, 163), 16f / 9).fittedTo(null, 2) shouldBe Size(288, 162)
    MeasuredFrame(Size(180, 135), 4f / 3).fittedTo(null, 2) shouldBe Size(178, 134)
    MeasuredFrame(Size(341, 192), 16f / 9).fittedTo(null, 2) shouldBe Size(342, 192)
  }

  // A frame wider than its size says, so its width runs past the ceiling before the height does.
  @Test
  fun `a width that passes the ceiling leads and the height follows it`() {
    MeasuredFrame(Size(100, 100), 2f).fittedTo(Size(100, 100), 2) shouldBe Size(100, 50)
    MeasuredFrame(Size(100, 100), 2f).fittedTo(Size(100, 100), 16) shouldBe Size(96, 48)
  }

  @Test
  fun `a side below the alignment grows to one step and no alignment is taken as one`() {
    MeasuredFrame(Size(10, 4)).fittedTo(null, 16) shouldBe Size(32, 16)
    MeasuredFrame(Size(1001, 601)).fittedTo(null, 0) shouldBe Size(1001, 601)
  }

  @Test
  fun `the tightest box takes the smaller of each side or whichever box was given`() {
    tightest(Size(1920, 2000), Size(3840, 1080)) shouldBe Size(1920, 1080)
    tightest(null, Size(640, 480)) shouldBe Size(640, 480)
    tightest(Size(640, 480), null) shouldBe Size(640, 480)
    tightest(null, null).shouldBeNull()
  }

  @Test
  fun `a copy writes the source's own codecs and audio format`() {
    val clip = fixture.clip(codec = "hvc1", audioRate = 37_800)
    val edit = composition(clip)
    val infos = fixture.infos(edit)
    val ask = Ask(ExportSpec(), fixture.device(), infos, emptyMap(), null)

    val format =
      outputFormatOf(
        ask,
        framingOf(clip, infos.getValue(clip.source)),
        gradeOf(path = ExportPath.Copy),
        encodingOf(SIZE, frameRate = FrameRate.of(30)),
        CodecChoice(AudioCodec.Opus, null),
        fixture.resolve(edit).tracks,
        Container.Mp4,
      )

    format shouldBe
      OutputFormat(
        SIZE,
        VideoCodec.Hevc,
        AudioCodec.Aac,
        null,
        FrameRate.of(30),
        AudioFormat(37_800, 2),
        null,
        null,
        Container.Mp4,
      )
  }

  @Test
  fun `a transcode writes the chosen codecs and the format the encoder takes`() {
    val clip = fixture.clip(codec = "hvc1", audioRate = 37_800)
    val edit = composition(clip)
    val infos = fixture.infos(edit)
    val device = fixture.device(audio = listOf(aac(listOf(44_100, 48_000), 1)))
    val ask = Ask(ExportSpec(), device, infos, emptyMap(), null)
    val framing = framingOf(clip, infos.getValue(clip.source))
    val tracks = fixture.resolve(edit).tracks

    val encoded =
      outputFormatOf(
        ask,
        framing,
        gradeOf(),
        encodingOf(SIZE, frameRate = FrameRate.of(25)),
        CodecChoice(AudioCodec.Aac, null),
        tracks,
        Container.Mp4,
      )
    val silent =
      outputFormatOf(
        ask,
        framing,
        gradeOf(),
        encodingOf(SIZE, frameRate = FrameRate.of(25)),
        CodecChoice(AudioCodec.None, null),
        tracks,
        Container.Mp4,
      )

    val mono = AudioFormat(44_100, 1)
    val audioBitrate = resolveAudioBitrate(ask.spec, AudioCodec.Aac, mono, null)
    encoded shouldBe
      OutputFormat(
        SIZE,
        VideoCodec.H264,
        AudioCodec.Aac,
        null,
        FrameRate.of(25),
        mono,
        null,
        audioBitrate,
        Container.Mp4,
      )
    silent.audioCodec shouldBe AudioCodec.None
    silent.audioFormat.shouldBeNull()
    silent.audioBitrate.shouldBeNull()
  }

  private fun tracksOf(vararg clips: Clip): List<ResolvedTrack> = fixture.resolve(composition(*clips)).tracks

  private fun aac(
    rates: List<Int>,
    channels: Int,
  ) = AudioEncoderCapability(AudioCodec.Aac, rates, channels)

  private companion object {
    val SIZE = Size(1920, 1080)
    val LADDER = listOf(VideoCodec.H264, VideoCodec.Hevc)
    val AAC = AudioEncoderCapability(AudioCodec.Aac, listOf(48_000), 2)
    val OPUS = AudioEncoderCapability(AudioCodec.Opus, listOf(48_000), 2)
  }
}
