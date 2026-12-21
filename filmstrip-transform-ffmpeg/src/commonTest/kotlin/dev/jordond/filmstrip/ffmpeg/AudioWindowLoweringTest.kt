package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.ffmpeg.internal.lowering.AudioWindow
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ClipOpening
import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AudioWindowLoweringTest : AudioLoweringCase() {
  private val fade =
    ResolvedGain(
      listOf(
        GainSegment(Duration.ZERO, 2.seconds, 0f, 1f),
        GainSegment(2.seconds, 4.seconds, 1f, 1f),
      ),
    )

  @Test
  fun `an export lowers the graph text it always has`() {
    val first = clip(4.seconds, curve = fade)
    val second = clip(3.seconds, speed = 2.0)
    val tracks =
      arrayOf(
        track(TrackContent.AudioAndVideo, first, second),
        track(TrackContent.Audio, clip(2.seconds), start = 5.seconds),
      )

    lower(*tracks, duration = 8.seconds).graph shouldBe EXPORT_GRAPH
  }

  @Test
  fun `a window cuts each track at its sample before the mix and shortens the mix`() {
    val lowered =
      lower(
        track(TrackContent.AudioAndVideo, clip(6.seconds)),
        track(TrackContent.Audio, clip(2.seconds), start = 5.seconds),
        duration = 7.seconds,
        window = AudioWindow(1.seconds),
      )

    lowered.graph shouldContain "atrim=start_sample=48000,asetpts=expr=PTS-STARTPTS[a0c0w]"
    lowered.graph shouldContain "[a0c0w]"
    lowered.graph shouldContain "amix=inputs=2"
    lowered.graph shouldContain "atrim=end=6.000000"
  }

  @Test
  fun `a seeked first clip counts its gain and its length from the seek`() {
    val laid = track(TrackContent.AudioAndVideo, clip(4.seconds, curve = fade))
    val lowered =
      lower(
        laid,
        duration = 4.seconds,
        window = AudioWindow(1.seconds, mapOf(laid.clips.first() to ClipOpening(1.seconds, 1.seconds))),
      )

    lowered.graph shouldContain "atrim=start=1.000000:end=4.000000"
    lowered.graph shouldContain "(t+48000/48000)"
    lowered.graph shouldContain "asetpts=expr=PTS-STARTPTS+48000/SR/TB,aresample=async=1:first_pts=0"
    lowered.graph shouldContain "atrim=start_sample=48000"
  }

  @Test
  fun `a sped up clip batches its first frame before the tempo stage in a seeked preview and in an export`() {
    val laid = track(TrackContent.AudioAndVideo, clip(4.seconds, speed = 32.0))
    val windowed =
      lower(
        laid,
        duration = 4.seconds,
        window = AudioWindow(1.seconds, mapOf(laid.clips.first() to ClipOpening(1.seconds, 1.seconds))),
      )
    val export = lower(laid, duration = 4.seconds)

    windowed.graph shouldContain "asetnsamples=n=1024:p=0,apad"
    export.graph shouldContain "asetnsamples=n=1024:p=0,apad"
  }

  @Test
  fun `a window past the seek trims only what the seek did not`() {
    val laid = track(TrackContent.AudioAndVideo, clip(4.seconds))
    val lowered =
      lower(
        laid,
        duration = 4.seconds,
        window = AudioWindow(1500.milliseconds, mapOf(laid.clips.first() to ClipOpening(1.seconds, 1.seconds))),
      )

    lowered.graph shouldContain "atrim=start_sample=${72_000}"
  }

  private companion object {
    val EXPORT_GRAPH =
      "[t0c0]atrim=start=0.000000:end=4.000000,asetpts=expr=PTS-STARTPTS," +
        "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo,asetnsamples=n=64:p=0," +
        "volume=volume=if(lt(t\\,2.000000)\\,0.0+(1.0-0.0)*clip((t-0.000000)/2.000000\\,0\\,1)\\,1.0)" +
        ":eval=frame[a0c0];" +
        "[t0c1]atrim=start=0.000000:end=3.000000,asetpts=expr=PTS-STARTPTS," +
        "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo,asetnsamples=n=1024:p=0," +
        "apad=pad_dur=0.240000,atempo=tempo=2.0,apad=whole_len=72000,atrim=end_sample=72000," +
        "asetpts=expr=PTS-STARTPTS[a0c1];[a0c0][a0c1]concat=n=2:v=0:a=1[at0];" +
        "[t1c0]atrim=start=0.000000:end=2.000000,asetpts=expr=PTS-STARTPTS," +
        "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo[a1c0];" +
        "[a1c0]adelay=delays=5000:all=1[ad1];" +
        "[at0][ad1]amix=inputs=2:duration=longest:dropout_transition=0:normalize=0[amixed];" +
        "[amixed]atrim=end=8.000000,asetpts=expr=PTS-STARTPTS,aresample=async=1:first_pts=0," +
        "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo[aout]"
  }
}
