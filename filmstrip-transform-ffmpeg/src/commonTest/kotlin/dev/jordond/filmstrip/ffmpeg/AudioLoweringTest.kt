package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.AudioLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FilterGraphBuilder
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.internal.lowering.volumeExpressions
import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AudioLoweringTest : AudioLoweringCase() {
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
}
