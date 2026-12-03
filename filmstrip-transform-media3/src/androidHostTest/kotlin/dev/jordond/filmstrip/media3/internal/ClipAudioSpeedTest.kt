package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.durationAfterEffectsUs
import com.google.common.collect.ImmutableList
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(InternalFilmstripApi::class)
class ClipAudioSpeedTest {
  @Test
  fun `speed one opens on the trim start and runs the trim`() = opensOnTheTrimStart(1.0)

  @Test
  fun `the slowest speed opens on the trim start and runs the shared length`() = opensOnTheTrimStart(1.0 / 32)

  @Test
  fun `a slow speed opens on the trim start and runs the shared length`() = opensOnTheTrimStart(0.3)

  @Test
  fun `a fast speed opens on the trim start and runs the shared length`() = opensOnTheTrimStart(1.7)

  @Test
  fun `media3 lays the next item after the shared length`() {
    listOf(1.0, 1.0 / 32, 0.3, 1.7).forEach { speed ->
      val length = outputLengthOf(TRIM, speed)
      val item =
        EditedMediaItem
          .Builder(MediaItem.EMPTY)
          .setRemoveVideo(true)
          .setEffects(Effects(clipAudioSpeed(LEAD, steady(speed), length), emptyList()))
          .build()

      item.durationAfterEffectsUs((LEAD + TRIM).inWholeMicroseconds) shouldBe length.inWholeMicroseconds
    }
  }

  @Test
  fun `speed one runs no stretch`() {
    clipAudioSpeed(LEAD, steady(1.0), TRIM).map { it::class } shouldContainExactly
      listOf(AudioStartDrop::class, AudioLengthPin::class)
  }

  @Test
  fun `a processor run over the result starts counting from the trim start`() {
    listOf(1.0, 1.0 / 32, 0.3, 1.7).forEach { speed ->
      val seen = PositionSeen()
      val pipeline =
        AudioProcessingPipeline(
          ImmutableList.copyOf(clipAudioSpeed(LEAD, steady(speed), outputLengthOf(TRIM, speed), listOf(seen))),
        )
      pipeline.configure(FORMAT)
      pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)

      seen.positionOffsetUs shouldBe 0L
    }
  }

  @Test
  fun `a stretch keeps the pitch of what it plays`() {
    val speed = 0.3
    val tone = ShortArray(LEAD_FRAMES + TRIM_FRAMES) { (sin(2 * PI * TONE_HZ * it / RATE) * PEAK).toInt().toShort() }

    val output = run(clipAudioSpeed(LEAD, steady(speed), outputLengthOf(TRIM, speed)), tone)

    val played = output.take(output.size / 2)
    val rises = played.zipWithNext().count { (before, after) -> before < 0 && after >= 0 }
    (rises * RATE.toDouble() / played.size) shouldBe (TONE_HZ plusOrMinus TONE_HZ * PITCH_TOLERANCE)
  }

  @Test
  fun `a ramp runs the length of its steps through one step stretch`() {
    val steps = rampSteps()

    val processors = clipAudioSpeed(LEAD, steps, steps.outputLength)
    val output = run(processors, sweep(LEAD_FRAMES + RAMP_FRAMES))

    processors.count { it is StepStretch } shouldBe 1
    processors.none { it is SonicAudioProcessor } shouldBe true
    output.size.toLong() shouldBe audioFramesOf(steps.outputLength, RATE)
    EditedMediaItem
      .Builder(MediaItem.EMPTY)
      .setRemoveVideo(true)
      .setEffects(Effects(processors, emptyList()))
      .build()
      .durationAfterEffectsUs((LEAD + RAMP_LENGTH).inWholeMicroseconds) shouldBe steps.outputLength.inWholeMicroseconds
  }

  @Test
  fun `a ramp plays the source its speed steps reach in the middle of each step`() {
    val steps = rampSteps()

    val output = run(clipAudioSpeed(LEAD, steps, steps.outputLength), sweep(LEAD_FRAMES + RAMP_FRAMES))

    val misses =
      steps.steps.drop(1).dropLast(1).map { step ->
        val middle = (step.outputFrom + step.outputTo) / 2
        val reached = steps.sourceOffsetAt(middle).toDouble(DurationUnit.SECONDS)
        val heard = output.sweepTimeAt(middle)
        withClue("factor ${step.factor} played source $heard s where the steps reach $reached s") {
          heard shouldBe (reached plusOrMinus SONIC_SPLICE_SECONDS)
        }
        abs(heard - reached)
      }

    misses.sorted()[misses.size / 2] shouldBeLessThanOrEqualTo SWEEP_TOLERANCE_SECONDS
  }

  private fun steady(speed: Double): SpeedSteps = steadySpeedSteps(speed, TRIM)

  private fun rampSteps(): SpeedSteps = speedStepsOf(RAMP, Duration.ZERO, RAMP_LENGTH, FrameRate.of(30))

  private fun sweep(frames: Int): ShortArray =
    ShortArray(frames) {
      val t = (it - LEAD_FRAMES).toDouble() / RATE
      (sin(2 * PI * (SWEEP_FROM_HZ * t + SWEEP_HZ_PER_SECOND / 2 * t * t)) * PEAK).toInt().toShort()
    }

  private fun ShortArray.sweepTimeAt(at: Duration): Double {
    val middle = at.toDouble(DurationUnit.SECONDS) * RATE
    val crossings =
      ((middle - SWEEP_WINDOW_FRAMES).toInt() until (middle + SWEEP_WINDOW_FRAMES).toInt())
        .filter { this[it - 1] < 0 && this[it] >= 0 }
        .map { (it - 1 + -this[it - 1].toDouble() / (this[it] - this[it - 1])) / RATE }
    val periods = crossings.zipWithNext { before, after -> after - before }.sorted()
    return (1 / periods[periods.size / 2] - SWEEP_FROM_HZ) / SWEEP_HZ_PER_SECOND
  }

  private fun opensOnTheTrimStart(speed: Double) {
    val length = outputLengthOf(TRIM, speed)
    val output = run(clipAudioSpeed(LEAD, steady(speed), length), ramp(LEAD_FRAMES + TRIM_FRAMES))

    output.first() shouldBe LEAD_FRAMES.toShort()
    output.size.toLong() shouldBe audioFramesOf(length, RATE)
  }

  private fun ramp(frames: Int): ShortArray = ShortArray(frames) { it.toShort() }

  private fun run(
    processors: List<AudioProcessor>,
    input: ShortArray,
  ): ShortArray {
    val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(processors))
    pipeline.configure(FORMAT)
    pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
    val output = mutableListOf<Short>()

    fun drain() {
      val bytes = pipeline.output.order(ByteOrder.nativeOrder())
      val samples = bytes.asShortBuffer()
      while (samples.hasRemaining()) output += samples.get()
      bytes.position(bytes.limit())
    }

    input.toList().chunked(CHUNK_FRAMES).forEach { chunk ->
      val bytes = ByteBuffer.allocateDirect(chunk.size * Short.SIZE_BYTES).order(ByteOrder.nativeOrder())
      chunk.forEach(bytes::putShort)
      bytes.flip()
      while (bytes.hasRemaining()) {
        pipeline.queueInput(bytes)
        drain()
      }
    }
    pipeline.queueEndOfStream()
    while (!pipeline.isEnded) drain()
    return output.toShortArray()
  }

  private class PositionSeen : BaseAudioProcessor() {
    var positionOffsetUs: Long? = null

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
      inputAudioFormat

    override fun queueInput(inputBuffer: ByteBuffer) {
      val output = replaceOutputBuffer(inputBuffer.remaining())
      output.put(inputBuffer)
      output.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
      positionOffsetUs = streamMetadata.positionOffsetUs
    }
  }

  private companion object {
    const val RATE = 48_000
    val FORMAT = AudioProcessor.AudioFormat(RATE, 1, C.ENCODING_PCM_16BIT)
    val LEAD = 25.milliseconds
    const val LEAD_FRAMES = 1_200
    val TRIM = 100.milliseconds
    const val TRIM_FRAMES = 4_800
    const val CHUNK_FRAMES = 1_024
    const val TONE_HZ = 1_000.0
    const val PEAK = 16_000
    const val PITCH_TOLERANCE = 0.02
    val RAMP_LENGTH = 2.seconds
    const val RAMP_FRAMES = 96_000
    val RAMP =
      ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(1.seconds, 0.25), SpeedPoint(2.seconds, 1.0)))
    const val SWEEP_FROM_HZ = 300.0
    const val SWEEP_HZ_PER_SECOND = 200.0
    const val SWEEP_WINDOW_FRAMES = 480
    const val SWEEP_TOLERANCE_SECONDS = 0.005
    const val SONIC_SPLICE_SECONDS = 0.15
  }
}
