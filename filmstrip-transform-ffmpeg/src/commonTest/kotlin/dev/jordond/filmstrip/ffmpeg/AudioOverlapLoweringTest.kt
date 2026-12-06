package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TrackContent
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AudioOverlapLoweringTest : AudioLoweringCase() {
  @Test
  fun `two overlapping clips are cut by sample and the overlap is summed`() {
    val lowered =
      lower(
        track(TrackContent.AudioAndVideo, clip(2.seconds), clip(2.seconds), overlap = 500.milliseconds),
        duration = 3500.milliseconds,
      )

    val graph = lowered.graph
    graph shouldContain "[a0c0]asplit=2[a0c0p1i][a0c0p2i]"
    graph shouldContain "[a0c0p1i]atrim=start_sample=0:end_sample=72000,asetpts=expr=PTS-STARTPTS[a0c0p1]"
    graph shouldContain "[a0c0p2i]atrim=start_sample=72000:end_sample=96000,asetpts=expr=PTS-STARTPTS[a0c0p2]"
    graph shouldContain "[a0c1]asplit=2[a0c1p0i][a0c1p1i]"
    graph shouldContain "[a0c1p0i]atrim=start_sample=0:end_sample=24000,asetpts=expr=PTS-STARTPTS[a0c1p0]"
    graph shouldContain "[a0c1p1i]atrim=start_sample=24000:end_sample=96000,asetpts=expr=PTS-STARTPTS[a0c1p1]"
    graph shouldContain "[a0c0p2][a0c1p0]amix=inputs=2:duration=longest:dropout_transition=0:normalize=0[a0x1]"
    graph shouldContain "[a0c0p1][a0x1][a0c1p1]concat=n=3:v=0:a=1[at0]"
  }

  @Test
  fun `a clip's length in an overlapped track is the difference of its sample positions`() {
    val lowered =
      lower(
        track(TrackContent.Audio, clip(1500.milliseconds), clip(1500.milliseconds), overlap = 500.milliseconds),
        duration = 2500.milliseconds,
      )

    lowered.graph shouldContain "apad=whole_len=72000,atrim=end_sample=72000,asetpts=expr=PTS-STARTPTS[a0c0]"
    lowered.graph shouldContain "apad=whole_len=72000,atrim=end_sample=72000,asetpts=expr=PTS-STARTPTS[a0c1]"
  }

  @Test
  fun `clips that only touch are joined with no mix`() {
    val lowered = lower(track(TrackContent.Audio, clip(1.seconds), clip(1.seconds)), duration = 2.seconds)

    lowered.graph shouldContain "concat=n=2:v=0:a=1[at0]"
    lowered.graph shouldNotContain "amix"
    lowered.graph shouldNotContain "asplit"
  }

  @Test
  fun `a clip with a window on each side is cut into three parts`() {
    val lowered =
      lower(
        track(
          TrackContent.Audio,
          clip(2.seconds),
          clip(2.seconds),
          clip(2.seconds),
          overlap = 500.milliseconds,
        ),
        duration = 5.seconds,
      )

    lowered.graph shouldContain "[a0c1]asplit=3[a0c1p0i][a0c1p1i][a0c1p2i]"
    lowered.graph shouldContain "concat=n=5:v=0:a=1[at0]"
    lowered.graph shouldContain "[a0c1p2][a0c2p0]amix="
  }
}
