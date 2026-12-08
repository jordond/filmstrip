package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.atempoStagesFor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class AudioSpeedLoweringTest : AudioLoweringCase() {
  @Test
  fun `a clip at speed stretches its window and pins it to its output length`() {
    listOf(0.7, 1.5).forEach { speed ->
      val length = outputLengthOf(3.seconds, speed)
      val lowered = lower(track(TrackContent.AudioAndVideo, clip(3.seconds, speed = speed)), length)
      val samples = (length.toDouble(DurationUnit.SECONDS) * 48_000).roundToLong()

      val filler = formatSeconds(0.12 * maxOf(speed, 1.0))

      lowered.graph shouldContain
        "[t0c0]atrim=start=${formatSeconds(0.0)}:end=${formatSeconds(3.0)},asetpts=expr=PTS-STARTPTS,$STEREO_FORMAT," +
        "asetnsamples=n=1024:p=0,apad=pad_dur=$filler,atempo=tempo=$speed,apad=whole_len=$samples," +
        "atrim=end_sample=$samples," +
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
}
