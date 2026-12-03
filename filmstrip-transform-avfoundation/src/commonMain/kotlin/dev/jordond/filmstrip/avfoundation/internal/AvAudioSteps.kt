package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.transform.internal.SpeedStep
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.set
import kotlinx.coroutines.ensureActive
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFoundation.AVAssetReaderStatusFailed
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalForeignApi::class)
internal suspend fun renderSteps(
  render: ClipAudioRender,
  format: AVAudioFormat,
  block: AVAudioPCMBuffer,
  source: String,
  emit: (AVAudioPCMBuffer) -> Unit,
) {
  val steps = render.clip.speed.steps
  val rate = render.sampleRate
  val fade = audioFramesOf(STEP_CROSSFADE, rate)
  val opens = steps.map { audioFramesOf(it.outputFrom, rate).coerceAtMost(render.frames) }
  val closes = opens.drop(1) + render.frames
  val fades =
    List(steps.size + 1) { join ->
      if (join == 0 || join == steps.size) {
        0
      } else {
        minOf(fade, closes[join - 1] - opens[join - 1], closes[join] - opens[join]).toInt()
      }
    }
  val out = Output(render.channels, block, emit)
  steps.forEachIndexed { index, step ->
    val before = fades[index] / 2
    val after = fades[index + 1] - fades[index + 1] / 2
    val frames = (closes[index] - opens[index] + before + after).toInt()
    val chunk = renderStep(render, step, before, after, frames, format, source)
    out.join(chunk, fades[index], fades[index + 1])
  }
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun renderStep(
  render: ClipAudioRender,
  step: SpeedStep,
  before: Int,
  after: Int,
  frames: Int,
  format: AVAudioFormat,
  source: String,
): Array<FloatArray> {
  val rate = render.sampleRate
  val sourceLength = render.clip.sourceDuration
  val lead = framesToDuration(audioFramesOf(STEP_PREROLL, rate) + before, rate)
  val trail = framesToDuration(audioFramesOf(STEP_PREROLL, rate) + after, rate)
  val readFrom = (step.sourceFrom - lead * step.factor).coerceAtLeast(Duration.ZERO)
  val readTo = minOf(sourceLength, step.sourceTo + trail * step.factor)
  val skip = (audioFramesOf(outputLengthOf(step.sourceFrom - readFrom, step.factor), rate) - before).coerceAtLeast(0)
  val chunk = Array(render.channels) { FloatArray(frames) }
  val block = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = RENDER_BLOCK_FRAMES)
  reading(render, render.clip.start + readFrom, readTo - readFrom, format, source) { feed, reader ->
    val engine = AVAudioEngine()
    try {
      engine.stretches(feed, format, step.factor, source)
      val total = skip + frames
      var read = 0L
      while (read < total) {
        ensureActive()
        engine.renderBlock(minOf(RENDER_BLOCK_FRAMES.toLong(), total - read).toUInt(), block, source)
        val planes = block.floatChannelData
        for (frame in 0 until block.frameLength.toInt()) {
          val at = read + frame - skip
          if (at < 0 || at >= frames) continue
          for (channel in 0 until render.channels) chunk[channel][at.toInt()] = planes?.get(channel)?.get(frame) ?: 0f
        }
        read += block.frameLength.toLong()
        feed.failedStatus?.let { throw AudioStretchFailure(refused(source, it)) }
        if (reader.status == AVAssetReaderStatusFailed) unreadable(source)
      }
    } finally {
      engine.stop()
    }
  }
  return chunk
}

@OptIn(ExperimentalForeignApi::class)
private class Output(
  private val channels: Int,
  private val block: AVAudioPCMBuffer,
  private val emit: (AVAudioPCMBuffer) -> Unit,
) {
  private var held = Array(channels) { FloatArray(0) }

  fun join(
    chunk: Array<FloatArray>,
    fadeIn: Int,
    fadeOut: Int,
  ) {
    for (channel in 0 until channels) {
      val tail = held[channel]
      for (frame in 0 until fadeIn) {
        val weight = (frame + 0.5f) / fadeIn
        chunk[channel][frame] = tail[frame] * (1 - weight) + chunk[channel][frame] * weight
      }
    }
    val kept = chunk[0].size - fadeOut
    write(chunk, kept)
    held = Array(channels) { chunk[it].copyOfRange(kept, chunk[it].size) }
  }

  private fun write(
    chunk: Array<FloatArray>,
    frames: Int,
  ) {
    var from = 0
    while (from < frames) {
      val count = minOf(RENDER_BLOCK_FRAMES.toInt(), frames - from)
      val planes = block.floatChannelData
      for (channel in 0 until channels) {
        val plane = planes?.get(channel) ?: continue
        for (frame in 0 until count) plane[frame] = chunk[channel][from + frame]
      }
      block.frameLength = count.toUInt()
      emit(block)
      from += count
    }
  }
}

private fun framesToDuration(
  frames: Long,
  rate: Int,
): Duration = (frames * MICROSECONDS / rate).microseconds

private const val MICROSECONDS = 1_000_000L

private val STEP_CROSSFADE: Duration = 10.milliseconds

private val STEP_PREROLL: Duration = 50.milliseconds
