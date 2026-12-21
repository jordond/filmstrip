package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSpec
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewArguments
import dev.jordond.filmstrip.ffmpeg.internal.preview.JAVA_SOUND_LINE_RATE
import dev.jordond.filmstrip.ffmpeg.internal.preview.PREVIEW_AUDIO_CHANNELS
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class PreviewAudioArgumentsTest {
  @Test
  fun `writes the audio label as raw samples at the line's rate and layout to the sink`() {
    val arguments = previewed(audioLabel = "a", sink = SINK)

    arguments.shouldContainInOrder(
      listOf("-map", "[a]", "-f", "s16le", "-ar", "$JAVA_SOUND_LINE_RATE", "-ac", "$PREVIEW_AUDIO_CHANNELS", SINK),
    )
    arguments.indexOf(SINK) shouldBe arguments.indexOf("[a]") + 7
  }

  @Test
  fun `keeps the picture's output on no audio`() {
    val arguments = previewed(audioLabel = "a", sink = SINK)

    arguments.indexOf("-an") shouldBe arguments.indexOf("[vshown]") + 1
    arguments.last() shouldBe "pipe:1"
  }

  @Test
  fun `discards the audio when no sink is given`() {
    val arguments = previewed(audioLabel = "a", sink = null)

    arguments.shouldContainInOrder(listOf("-map", "[a]", "-f", "null", "-"))
    arguments shouldNotContain "s16le"
  }

  @Test
  fun `writes no audio output for an edit with no audio label`() {
    val arguments = previewed(audioLabel = null, sink = SINK)

    arguments shouldNotContain SINK
    arguments shouldNotContain "s16le"
  }

  private fun previewed(
    audioLabel: String?,
    sink: String?,
  ): List<String> =
    Invocation(
      inputs = listOf(InputSpec(InputSource.OfPath("/fixtures/a.mp4"))),
      filterGraph = "[0:v]null[v];[0:a]anull[a]",
      videoLabel = "v",
      audioLabel = audioLabel,
      output = PREVIEW_OUTPUT,
      videoEncoder = "libx264",
      duration = 1.seconds,
    ).previewArguments(
      PREVIEW_TOOLCHAIN,
      FfmpegConfig(),
      listOf("/fixtures/a.mp4"),
      emptyList(),
      Duration.ZERO,
      audioSink = sink,
    )

  private companion object {
    const val SINK = "unix:/tmp/fs-x/s"
  }
}
