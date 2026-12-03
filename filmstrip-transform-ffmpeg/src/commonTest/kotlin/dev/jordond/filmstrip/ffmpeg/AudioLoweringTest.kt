package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.audio.PlatformAudioEffect
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.ffmpeg.internal.lowering.AudioLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FilterGraphBuilder
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSpec
import dev.jordond.filmstrip.ffmpeg.internal.lowering.atempoStagesFor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.internal.lowering.volumeExpressions
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedAudioEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class AudioLoweringTest {
  @Test
  fun `a clip's audio effect is written after its stretch and ahead of its level`() {
    val lowered =
      lower(
        track(TrackContent.AudioAndVideo, clip(2.seconds, gain = 0.5f, speed = 2.0, effects = listOf(ECHO))),
        duration = 1.seconds,
      )

    val chain = lowered.graph.substringBefore("[a0c0]")
    chain shouldContain "atempo=tempo=2.0"
    chain.substringAfter("atempo=") shouldContain "aecho=in_gain=0.8"
    chain.substringAfter("aecho=") shouldContain "volume=volume=0.5"
    chain.substringBefore("aecho=") shouldNotContain "volume="
  }

  @Test
  fun `a clip's audio effect is put back to the clip's own length and format`() {
    val lowered =
      lower(track(TrackContent.AudioAndVideo, clip(2.seconds, effects = listOf(ECHO))), duration = 2.seconds)

    lowered.graph shouldContain
      "aecho=in_gain=0.8,$STEREO_FORMAT,apad=whole_len=96000,atrim=end_sample=96000,asetpts=expr=PTS-STARTPTS[a0c0]"
  }

  @Test
  fun `a later clip's audio effect reads composition time`() {
    val lowered =
      lower(
        track(TrackContent.AudioAndVideo, clip(1500.milliseconds), clip(2.seconds, effects = listOf(ECHO))),
        duration = 3500.milliseconds,
      )

    lowered.graph shouldContain "asetpts=expr=PTS-STARTPTS+${formatSeconds(1.5)}/TB,aecho=in_gain=0.8"
    lowered.graph.substringBefore("[a0c0]") shouldNotContain "aecho"
  }

  @Test
  fun `the composition's audio effects are written after the mix is cut and pinned`() {
    val lowered =
      lower(
        track(TrackContent.AudioAndVideo, clip(2.seconds, gain = 0.5f)),
        track(TrackContent.Audio, clip(2.seconds)),
        duration = 2.seconds,
        mixEffects = listOf(ECHO),
      )

    val finish = lowered.graph.substringAfter("[amixed]")
    finish shouldContain
      "$STEREO_FORMAT,aecho=in_gain=0.8,$STEREO_FORMAT,apad=whole_len=96000,atrim=end_sample=96000," +
      "asetpts=expr=PTS-STARTPTS[aout]"
    lowered.graph.substringBefore("amix=") shouldNotContain "aecho"
  }

  @Test
  fun `the composition's audio effects run over silence when no track carries sound`() {
    val lowered = lower(track(TrackContent.Video, clip(2.seconds)), duration = 2.seconds, mixEffects = listOf(ECHO))

    lowered.graph shouldContain "$STEREO_FORMAT,aecho=in_gain=0.8,$STEREO_FORMAT,apad=whole_len=96000"
  }

  @Test
  fun `a plan with no track carrying sound writes silence for the whole composition`() {
    val lowered = lower(track(TrackContent.Video, clip(2.seconds)), duration = 2.seconds)

    lowered.output shouldBe "aout"
    val generated = lowered.inputs.single()
    generated.source.shouldBeInstanceOf<InputSource.Generated>().description shouldBe "anullsrc=r=48000:cl=stereo"
    generated.durationSeconds shouldBe 2.0
    lowered.graph shouldBe "[0:a]asetpts=expr=PTS-STARTPTS,$STEREO_FORMAT[aout]"
  }

  @Test
  fun `a single clip is trimmed to its window and cut to the composition`() {
    val lowered = lower(track(TrackContent.AudioAndVideo, clip(1.seconds, from = 500.milliseconds)), 1.seconds)

    lowered.inputs.size shouldBe 0
    lowered.graph shouldContain
      "[t0c0]atrim=start=${formatSeconds(0.5)}:end=${formatSeconds(1.5)},asetpts=expr=PTS-STARTPTS," +
      "$STEREO_FORMAT[a0c0]"
    lowered.graph shouldContain "[a0c0]atrim=end=${formatSeconds(1.0)},asetpts=expr=PTS-STARTPTS," +
      "aresample=async=1:first_pts=0,$STEREO_FORMAT[aout]"
  }

  @Test
  fun `a clip with no audio holds its slot with silence of its own length`() {
    val silent = clip(750.milliseconds, hasAudio = false)
    val lowered = lower(track(TrackContent.AudioAndVideo, clip(1.seconds), silent, clip(1.seconds)), 2_750.milliseconds)

    val filler = lowered.inputs.single()
    filler.source.shouldBeInstanceOf<InputSource.Generated>().description shouldBe "anullsrc=r=48000:cl=stereo"
    filler.durationSeconds shouldBe 0.75
    lowered.graph shouldContain "[0:a]asetpts=expr=PTS-STARTPTS,$STEREO_FORMAT[a0c1]"
    lowered.graph shouldContain "[t0c2]atrim"
    lowered.graph shouldContain "[a0c0][a0c1][a0c2]concat=n=3:v=0:a=1[at0]"
  }

  @Test
  fun `a track that opens late is delayed to its own start`() {
    val bed = track(TrackContent.Audio, clip(1.seconds), start = 1_250.milliseconds)

    val lowered = lower(bed, duration = 2_250.milliseconds)

    lowered.graph shouldContain "[a0c0]adelay=delays=1250:all=1[ad0]"
    lowered.graph shouldContain "[ad0]atrim=end="
  }

  @Test
  fun `two tracks mix as long as the longer one`() {
    val primary = track(TrackContent.AudioAndVideo, clip(2.seconds))
    val bed = track(TrackContent.Audio, clip(1_500.milliseconds), start = 1.seconds)

    val lowered = lower(primary, bed, duration = 2_500.milliseconds)

    lowered.graph shouldNotContain "anullsrc"
    lowered.graph shouldContain
      "[a0c0][ad1]amix=inputs=2:duration=longest:dropout_transition=0:normalize=0[amixed]"
    lowered.graph shouldContain "[amixed]atrim=end=${formatSeconds(2.5)}"
  }

  @Test
  fun `a video only track takes no part in the mix`() {
    val picture = track(TrackContent.Video, clip(2.seconds))
    val bed = track(TrackContent.Audio, clip(2.seconds))

    val lowered = lower(picture, bed, duration = 2.seconds)

    lowered.graph shouldNotContain "amix"
    lowered.graph shouldNotContain "a0c0"
    lowered.graph shouldContain "[a1c0]atrim=end="
  }

  @Test
  fun `a clip at speed stretches its window and pins it to its output length`() {
    listOf(0.7, 1.5).forEach { speed ->
      val length = outputLengthOf(3.seconds, speed)
      val lowered = lower(track(TrackContent.AudioAndVideo, clip(3.seconds, speed = speed)), length)
      val samples = (length.toDouble(DurationUnit.SECONDS) * 48_000).roundToLong()

      val filler = formatSeconds(0.12 * maxOf(speed, 1.0))

      lowered.graph shouldContain
        "[t0c0]atrim=start=${formatSeconds(0.0)}:end=${formatSeconds(3.0)},asetpts=expr=PTS-STARTPTS,$STEREO_FORMAT," +
        "apad=pad_dur=$filler,atempo=tempo=$speed,apad=whole_len=$samples,atrim=end_sample=$samples," +
        "asetpts=expr=PTS-STARTPTS[a0c0]"
    }
  }

  @Test
  fun `a stretch fills atempo with silence that the cut then drops`() {
    val fast = lower(track(TrackContent.AudioAndVideo, clip(500.milliseconds, speed = 32.0)), 16.milliseconds)
    fast.graph shouldContain "apad=pad_dur=${formatSeconds(3.84)},atempo=tempo=32.0,"

    val slow = lower(track(TrackContent.AudioAndVideo, clip(1.milliseconds, speed = 1.0 / 32)), 32.milliseconds)
    slow.graph shouldContain "apad=pad_dur=${formatSeconds(0.12)},atempo=tempo=0.5,"
  }

  @Test
  fun `a ramped clip stretches each step on its own and crossfades the joins`() {
    val ramp = ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(2.seconds, 0.4)))
    val steps = speedStepsOf(ramp, Duration.ZERO, 2.seconds, FrameRate.of(30))
    val lowered = lower(track(TrackContent.AudioAndVideo, clip(2.seconds, steps = steps)), steps.outputLength)
    val chains = lowered.graph.split(";")
    val samples = (steps.outputLength.toDouble(DurationUnit.SECONDS) * 48_000).roundToLong()

    chains.single { it.startsWith("[a0c0r]asplit=") } shouldContain "asplit=${steps.steps.size}"
    chains.count { "acrossfade=d=${formatSeconds(0.01)}" in it } shouldBe steps.steps.size - 1
    chains.single { it.startsWith("[a0c0rx${steps.steps.size - 2}]") } shouldContain
      "apad=whole_len=$samples,atrim=end_sample=$samples"
    steps.steps.forEachIndexed { index, step ->
      val chunk = chains.single { it.startsWith("[a0c0ri$index]") }
      val tempos = Regex("atempo=tempo=([0-9.E-]+)").findAll(chunk).map { it.groupValues[1].toDouble() }.toList()
      tempos shouldBe atempoStagesFor(step.factor)
      val cut =
        Regex(
          "atrim=start=([0-9.]+):end=([0-9.]+),asetpts=expr=PTS-STARTPTS\\[",
        ).find(chunk).shouldNotBeNull().groupValues
      val joins = listOf(index > 0, index < steps.steps.lastIndex).count { it } * 0.005
      (cut[2].toDouble() - cut[1].toDouble()) shouldBe
        ((step.outputTo - step.outputFrom).toDouble(DurationUnit.SECONDS) + joins plusOrMinus 0.000_002)
    }
    steps.steps.minOf { it.factor } shouldBeLessThan 0.5
  }

  @Test
  fun `a clip at speed one takes no stretch`() {
    val lowered = lower(track(TrackContent.AudioAndVideo, clip(3.seconds)), 3.seconds)

    lowered.graph shouldNotContain "atempo"
    lowered.graph shouldNotContain "apad"
  }

  @Test
  fun `a silent clip at speed holds its output length with nothing to stretch`() {
    val length = outputLengthOf(3.seconds, 1.5)
    val lowered = lower(track(TrackContent.AudioAndVideo, clip(3.seconds, hasAudio = false, speed = 1.5)), length)

    lowered.inputs.single().durationSeconds shouldBe length.toDouble(DurationUnit.SECONDS)
    lowered.graph shouldNotContain "atempo"
  }

  @Test
  fun `a speed under one stage of atempo chains stages that multiply out to it`() {
    atempoStagesFor(0.7) shouldBe listOf(0.7)
    atempoStagesFor(0.5) shouldBe listOf(0.5)
    atempoStagesFor(0.2) shouldBe listOf(0.5, 0.5, 0.8)
    atempoStagesFor(CLIP_SPEED_RANGE.start) shouldBe List(5) { 0.5 }
    atempoStagesFor(1.5) shouldBe listOf(1.5)
    atempoStagesFor(CLIP_SPEED_RANGE.endInclusive) shouldBe listOf(CLIP_SPEED_RANGE.endInclusive)
  }

  @Test
  fun `a constant gain is one volume and unity is none`() {
    val quiet = lower(track(TrackContent.Audio, clip(1.seconds, gain = 0.5f)), 1.seconds)
    val unity = lower(track(TrackContent.Audio, clip(1.seconds)), 1.seconds)

    quiet.graph shouldContain "$STEREO_FORMAT,volume=volume=0.5[a0c0]"
    unity.graph shouldNotContain "volume"
  }

  @Test
  fun `a ramping gain is cut into small frames and evaluated per frame`() {
    val ramp =
      ResolvedGain(
        listOf(
          GainSegment(Duration.ZERO, 400.milliseconds, 0.2f, 0.8f),
          GainSegment(400.milliseconds, 1.seconds, 0.8f, 0.3f),
        ),
      )
    val lowered = lower(track(TrackContent.Audio, clip(1.seconds, curve = ramp)), 1.seconds)

    val volumes = volumeExpressions(ramp).map { FilterNode("volume", "volume" to it, "eval" to "frame") }.render()
    lowered.graph shouldContain "$STEREO_FORMAT,asetnsamples=n=64:p=0,$volumes[a0c0]"
  }

  @Test
  fun `a mono output pins every branch to a mono layout`() {
    val lowered = lower(track(TrackContent.Audio, clip(1.seconds)), duration = 1.seconds, channels = 1)

    lowered.graph shouldContain "channel_layouts=mono"
    lowered.graph shouldNotContain "channel_layouts=stereo"
  }

  @Test
  fun `a plan with no audio format is refused`() {
    val negotiated = composition(listOf(track(TrackContent.Audio, clip(1.seconds))), 1.seconds, format = null)

    assertFailsWith<IllegalStateException> {
      AudioLowering(negotiated, FilterGraphBuilder(), mutableListOf()) { _, _ -> "" }
    }
  }

  private class Lowered(
    val output: String,
    val graph: String,
    val inputs: List<InputSpec>,
  )

  private fun lower(
    vararg tracks: ResolvedTrack,
    duration: Duration,
    channels: Int = 2,
    mixEffects: List<FilterNode> = emptyList(),
  ): Lowered {
    val graph = FilterGraphBuilder()
    val inputs = mutableListOf<InputSpec>()
    val format = AudioFormat(sampleRate = 48_000, channelCount = channels)
    val output =
      AudioLowering(composition(tracks.toList(), duration, format, mixEffects), graph, inputs) { track, clip ->
        "t${track}c$clip"
      }.build()
    return Lowered(output, graph.build(output), inputs)
  }

  private fun lower(
    track: ResolvedTrack,
    duration: Duration,
    channels: Int = 2,
  ): Lowered = lower(*arrayOf(track), duration = duration, channels = channels)

  private fun track(
    content: TrackContent,
    vararg clips: ResolvedClip,
    start: Duration = Duration.ZERO,
  ): ResolvedTrack {
    var at = start
    val laid = clips.map { it.laidAt(at).also { _ -> at += it.outputDuration } }
    return ResolvedTrack(content = content, looping = false, start = start, clips = laid)
  }

  private fun clip(
    length: Duration,
    from: Duration = Duration.ZERO,
    hasAudio: Boolean = true,
    gain: Float = 1f,
    curve: ResolvedGain = ResolvedGain.constant(gain, Duration.ZERO, length),
    speed: Double = 1.0,
    effects: List<FilterNode> = emptyList(),
    steps: SpeedSteps = steadySpeedSteps(speed, length),
  ): ResolvedClip =
    ResolvedClip(
      audioEffects = effects.asAudioEffects(),
      source = MediaSource.ofPath("/clips/sound.m4a"),
      info =
        MediaInfo(
          duration = 10.seconds,
          video = null,
          audioTracks =
            listOfNotNull(
              if (hasAudio) {
                AudioTrackInfo(
                  AudioTrackId(1),
                  trackCodecOf("mp4a"),
                  48_000,
                  2,
                  null,
                  language = null,
                  isDefault = true,
                )
              } else {
                null
              },
            ),
          isExportable = true,
        ),
      start = from,
      end = from + length,
      effects = emptyList(),
      gain = curve,
      startsAtKeyFrame = false,
      span = TimeRange.of(Duration.ZERO, steps.outputLength),
      sourceIndex = 0,
      speed = steps,
    )

  private fun ResolvedClip.laidAt(at: Duration): ResolvedClip =
    ResolvedClip(
      source = source,
      info = info,
      start = start,
      end = end,
      effects = effects,
      gain = gain,
      startsAtKeyFrame = startsAtKeyFrame,
      span = TimeRange.of(at, at + outputDuration),
      sourceIndex = sourceIndex,
      speed = speed,
      audioEffects = audioEffects,
    )

  private fun List<FilterNode>.asAudioEffects(): List<ResolvedAudioEffect> =
    if (isEmpty()) emptyList() else listOf(ResolvedAudioEffect(EffectId("test.filters"), PlatformAudioEffect(this)))

  private fun composition(
    tracks: List<ResolvedTrack>,
    duration: Duration,
    format: AudioFormat?,
    mixEffects: List<FilterNode> = emptyList(),
  ): ResolvedComposition =
    ResolvedComposition(
      mixAudioEffects = mixEffects.asAudioEffects(),
      tracks = tracks,
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = OUTPUT,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = format,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = OUTPUT,
      fill = Fill.Black,
      duration = duration,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      path = ExportPath.Transcode,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
    )

  private companion object {
    val OUTPUT = Size(1280, 720)
    val ECHO = FilterNode("aecho", "in_gain" to "0.8")
    const val STEREO_FORMAT = "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo"
  }
}
