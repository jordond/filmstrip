@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.preview

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedAudioEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.audio.BrowserAudioMix
import dev.jordond.filmstrip.webcodecs.internal.audio.ClipStretch
import dev.jordond.filmstrip.webcodecs.internal.audio.MixWindows
import dev.jordond.filmstrip.webcodecs.internal.audio.StretchedAudio
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBufferSourceNode
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioContext
import dev.jordond.filmstrip.webcodecs.internal.interop.InputAudioTrack
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/**
 * The composition's audio, played through a live graph, and the clock that graph carries.
 *
 * The graph is the export mixer's: the same placement, the same decode, the same stretcher and the same
 * wiring, fed a live context instead of an offline one. Everything runs through one master gain, so
 * monitor volume is one write however many clips are sounding.
 *
 * Clips are scheduled a window at a time rather than all at once, so a long composition costs one
 * window of decoded audio however long it runs. A clip at speed 1 decodes each window's slice as it is.
 * A clip at another speed keeps one [ClipStretch] open for as long as it plays, so one window joins the
 * next with no click and a decoder carries on instead of starting again. Asking for a new start throws
 * those away, and the clip opens again where the new start lands.
 *
 * A composition with an audio effect anywhere is not wired clip by clip. Each window of it is rendered by the export
 * mixer at the context's own rate, effects and gain curves included, and the finished window is what gets scheduled.
 * So a clip's effect runs over its audio in one unbroken stream ahead of its gain, the composition's effects run on
 * the mix, and both carry their state from one window to the next. A new start opens them again with none.
 *
 * A context starts suspended until the page has had a user gesture. `resume` is issued and never
 * waited on, because the Web Audio spec parks its promise rather than rejecting it when a page is
 * not allowed to start, and a caller that waited would hang for as long as the user did not click.
 * [isRunning] and [onStateChanged] are the signals worth reading instead.
 *
 * @param mixEffects The composition's audio effects, read again for every window.
 * @param channelCount How many channels a window of a composition with audio effects is mixed to.
 * @param onGain Told the clip, the position and the gain curve each slice of a clip is scheduled with.
 * @param onScheduled Told about each stretch of audio a clip at a speed other than 1 schedules, and each window of a
 * composition with audio effects.
 */
@InternalFilmstripApi
public class BrowserAudioPreview internal constructor(
  private val tracks: () -> List<ResolvedTrack>,
  private val sources: SourceCache,
  private val mixEffects: () -> List<ResolvedAudioEffect> = { emptyList() },
  private val channelCount: Int = 2,
  private val onGain: (ResolvedClip, Duration, ResolvedGain) -> Unit = { _, _, _ -> },
  private val onScheduled: (StretchedAudio) -> Unit = {},
) {
  private val context = AudioContext()
  private val master = context.createGain()
  private val sounding = mutableListOf<AudioBufferSourceNode>()

  private var anchorContextTime = 0.0
  private var anchorPosition = Duration.ZERO
  private var scheduledTo = Duration.ZERO
  private var running = false
  private var released = false
  private var run = PlaybackRun()

  init {
    master.connect(context.destination)
  }

  /**
   * Whether the browser is letting this graph run. False means the page still owes a user gesture.
   */
  public val isRunning: Boolean get() = context.state == RUNNING

  /**
   * Where the playhead is, read off the audio hardware's own clock.
   *
   * A suspended context does not advance its clock, so this holds still until the browser lets the
   * graph run rather than drifting ahead of the audio.
   */
  public val position: Duration
    get() = anchorPosition + (context.currentTime - anchorContextTime).seconds

  /**
   * Calls [listener] whenever the browser changes its mind about letting the graph run.
   */
  public fun onStateChanged(listener: () -> Unit) {
    context.addEventListener(STATE_CHANGE, listener)
  }

  /**
   * Sets monitor volume, which a suspended context accepts and applies when it resumes.
   */
  public fun setVolume(volume: Float) {
    master.gain.value = volume.coerceIn(0f, 1f)
  }

  /**
   * Asks the browser to run the graph and schedules the first window from [from].
   */
  public suspend fun start(from: Duration) {
    if (released) return
    stopSounding()
    run.close()
    run = PlaybackRun()
    context.resume()
    anchorContextTime = context.currentTime
    anchorPosition = from
    scheduledTo = from
    running = true
    pump(from)
  }

  /**
   * Schedules whatever has come inside the look-ahead since the last call.
   *
   * A pass can suspend on a decode, so a [stop] or [release] that lands mid-pump ends it before the
   * next window is scheduled, and drops what the decode comes back with. A pump that arrives while
   * another is still working leaves it to finish, since the two would otherwise feed one stretcher.
   */
  public suspend fun pump(position: Duration) {
    val current = run
    if (current.pumping) return
    current.pumping = true
    try {
      val horizon = position + SCHEDULE_AHEAD
      while (!released && running && current === run && scheduledTo < horizon) {
        val to = minOf(scheduledTo + SCHEDULE_WINDOW, horizon)
        scheduleBetween(scheduledTo, to, current)
        if (current === run) scheduledTo = to
      }
    } finally {
      current.pumping = false
    }
  }

  /**
   * Silences everything scheduled and stops the clock advancing the playhead.
   */
  public fun stop() {
    running = false
    stopSounding()
    run.close()
    run = PlaybackRun()
  }

  public fun release() {
    if (released) return
    released = true
    stop()
    master.disconnect()
    context.close()
  }

  private suspend fun scheduleBetween(
    from: Duration,
    to: Duration,
    current: PlaybackRun,
  ) {
    val laid = tracks()
    val onMix = mixEffects()
    if (onMix.isNotEmpty() || laid.any { track -> track.clips.any { it.audioEffects.isNotEmpty() } }) {
      scheduleMixed(from, to, laid, onMix, current)
      return
    }
    current.closeMix()
    BrowserAudioMix.placed(laid).forEach { placed ->
      val clip = placed.clip
      val period = clip.outputDuration
      if (clip.gain.peak <= 0f || period <= Duration.ZERO) return@forEach

      val start = maxOf(placed.offset, from)
      val closes = placed.offset + period
      val end = minOf(closes, to)
      if (end <= start) return@forEach

      val audioTrack = sources.open(clip.source)?.audioTrack(clip.audioTrack) ?: return@forEach
      val slice =
        if (clip.speed.constantFactor == 1.0) {
          val into = clip.start + (start - placed.offset)
          val until = clip.start + (end - placed.offset)
          BrowserAudioMix
            .decode(audioTrack, into.asSeconds(), until.asSeconds(), context)
            ?.let { ScheduledSlice(it, start.asSeconds()) }
        } else {
          stretchedSlice(clip, start, end, closes, audioTrack, current)
        }
      if (current !== run) return
      if (slice == null) return@forEach

      val curve = BrowserAudioMix.curveFor(clip.gain, start - placed.offset, end - start)
      onGain(clip, start, curve)

      sounding +=
        BrowserAudioMix.schedule(
          context = context,
          buffer = slice.buffer,
          gain = curve,
          offsetSeconds = contextTimeFor(slice.opensAtSeconds),
          into = master,
        )
    }
  }

  private suspend fun scheduleMixed(
    from: Duration,
    to: Duration,
    laid: List<ResolvedTrack>,
    onMix: List<ResolvedAudioEffect>,
    current: PlaybackRun,
  ) {
    val rate = context.sampleRate.toInt()
    val start = audioFramesOf(from, rate).toInt()
    val length = audioFramesOf(to, rate).toInt() - start
    if (length <= 0) return

    val mixed = current.mixFrom(start) { MixWindows(AudioFormat(rate, channelCount), sources, origin = start) }
    val buffer = mixed.windows.render(laid, onMix, start, length)
    mixed.rendered = start + length
    if (current !== run || buffer == null) return

    val opensAtSeconds = mixed.scheduled.toDouble() / rate
    mixed.scheduled += buffer.length
    onScheduled(buffer.asStretch(opensAtSeconds))
    sounding +=
      BrowserAudioMix.schedule(
        context = context,
        buffer = buffer,
        gain = ResolvedGain.constant(1f, Duration.ZERO, to - from),
        offsetSeconds = contextTimeFor(opensAtSeconds),
        into = master,
      )
  }

  private fun AudioBuffer.asStretch(opensAtSeconds: Double): StretchedAudio {
    val channels =
      Array(numberOfChannels) { channel ->
        val data = getChannelData(channel)
        FloatArray(length) { data.at(it) }
      }
    return StretchedAudio(channels, length, sampleRate.toInt(), opensAtSeconds)
  }

  private suspend fun stretchedSlice(
    clip: ResolvedClip,
    start: Duration,
    end: Duration,
    closes: Duration,
    audioTrack: InputAudioTrack,
    current: PlaybackRun,
  ): ScheduledSlice? {
    val pass = PlayedPass.of(clip)
    val stretch =
      current.stretches[pass] ?: ClipStretch.of(clip, start, audioTrack).also { opened ->
        if (current !== run) return null
        current.stretches[pass] = opened
      }
    val audio = stretch.between(start, end)
    if (current !== run) return null
    if (end >= closes) current.stretches.remove(pass)?.close()
    if (audio == null) return null
    onScheduled(audio)
    return ScheduledSlice(audio.toBuffer(context), audio.opensAtSeconds)
  }

  private fun contextTimeFor(positionSeconds: Double): Double =
    anchorContextTime + positionSeconds - anchorPosition.asSeconds()

  private fun stopSounding() {
    sounding.forEach { node ->
      node.stop()
      node.disconnect()
    }
    sounding.clear()
  }

  private fun Duration.asSeconds(): Double = toDouble(DurationUnit.SECONDS)

  private class PlaybackRun {
    val stretches = mutableMapOf<PlayedPass, ClipStretch>()
    var pumping = false
    private var mix: MixedRun? = null

    fun mixFrom(
      start: Int,
      open: () -> MixWindows,
    ): MixedRun {
      val running = mix
      if (running != null && running.rendered == start) return running
      closeMix()
      closeStretches()
      return MixedRun(open(), start).also { mix = it }
    }

    fun closeMix() {
      mix?.windows?.close()
      mix = null
    }

    fun close() {
      closeStretches()
      closeMix()
    }

    private fun closeStretches() {
      stretches.values.forEach { it.close() }
      stretches.clear()
    }
  }

  private class MixedRun(
    val windows: MixWindows,
    start: Int,
  ) {
    var rendered = start
    var scheduled = start.toLong()
  }

  private class ScheduledSlice(
    val buffer: AudioBuffer,
    val opensAtSeconds: Double,
  )

  private data class PlayedPass(
    val source: MediaSource,
    val start: Duration,
    val end: Duration,
    val opensAt: Duration,
    val speed: SpeedSteps,
  ) {
    companion object {
      fun of(clip: ResolvedClip): PlayedPass =
        PlayedPass(clip.source, clip.start, clip.end, clip.span.start, clip.speed)
    }
  }

  private companion object {
    const val RUNNING = "running"
    const val STATE_CHANGE = "statechange"

    val SCHEDULE_AHEAD = 500.milliseconds

    val SCHEDULE_WINDOW = 250.milliseconds
  }
}
