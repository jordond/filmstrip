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
    out.open(frames, fades[index], fades[index + 1])
    renderStep(render, step, before, after, frames, format, source, out)
  }
  out.finish()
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
  out: Output,
) {
  val rate = render.sampleRate
  val sourceLength = render.clip.sourceDuration
  val lead = framesToDuration(audioFramesOf(STEP_PREROLL, rate) + before, rate)
  val trail = framesToDuration(audioFramesOf(STEP_PREROLL, rate) + after, rate)
  val readFrom = (step.sourceFrom - lead * step.factor).coerceAtLeast(Duration.ZERO)
  val readTo = minOf(sourceLength, step.sourceTo + trail * step.factor)
  val skip = (audioFramesOf(outputLengthOf(step.sourceFrom - readFrom, step.factor), rate) - before).coerceAtLeast(0)
  val scratch = Array(render.channels) { FloatArray(RENDER_BLOCK_FRAMES.toInt()) }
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
        var kept = 0
        for (frame in 0 until block.frameLength.toInt()) {
          val at = read + frame - skip
          if (at < 0 || at >= frames) continue
          for (channel in 0 until render.channels) scratch[channel][kept] = planes?.get(channel)?.get(frame) ?: 0f
          kept++
        }
        out.put(scratch, kept)
        read += block.frameLength.toLong()
        feed.failedStatus?.let { throw AudioStretchFailure(refused(source, it)) }
        if (reader.status == AVAssetReaderStatusFailed) unreadable(source)
      }
    } finally {
      engine.stop()
    }
  }
}

@OptIn(ExperimentalForeignApi::class)
private class Output(
  private val channels: Int,
  private val block: AVAudioPCMBuffer,
  private val emit: (AVAudioPCMBuffer) -> Unit,
) {
  private var held = Array(channels) { FloatArray(0) }
  private var next = held
  private var fadeIn = 0
  private var keep = 0
  private var at = 0
  private var filled = 0

  fun open(
    frames: Int,
    fadeIn: Int,
    fadeOut: Int,
  ) {
    held = next
    next = Array(channels) { FloatArray(fadeOut) }
    this.fadeIn = fadeIn
    keep = frames - fadeOut
    at = 0
  }

  fun put(
    samples: Array<FloatArray>,
    count: Int,
  ) {
    val planes = block.floatChannelData
    for (index in 0 until count) {
      val position = at + index
      if (position >= keep) {
        for (channel in 0 until channels) next[channel][position - keep] = samples[channel][index]
        continue
      }
      val weight = if (position < fadeIn) (position + 0.5f) / fadeIn else 1f
      for (channel in 0 until channels) {
        val sample = samples[channel][index]
        val mixed = if (position < fadeIn) held[channel][position] * (1 - weight) + sample * weight else sample
        planes?.get(channel)?.set(filled, mixed)
      }
      filled++
      if (filled == RENDER_BLOCK_FRAMES.toInt()) flush()
    }
    at += count
  }

  fun finish() {
    if (filled > 0) flush()
  }

  private fun flush() {
    block.frameLength = filled.toUInt()
    emit(block)
    filled = 0
  }
}

private fun framesToDuration(
  frames: Long,
  rate: Int,
): Duration = (frames * MICROSECONDS / rate).microseconds

private const val MICROSECONDS = 1_000_000L

private val STEP_CROSSFADE: Duration = 10.milliseconds

private val STEP_PREROLL: Duration = 50.milliseconds
