@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.audio

import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.audio.KernelChain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedAudioEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.runsAs
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportFailure
import dev.jordond.filmstrip.webcodecs.internal.PulledStream
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.audio.BrowserAudioMix.PAD
import dev.jordond.filmstrip.webcodecs.internal.failure.decoderSite
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBufferSink
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBufferSourceNode
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioNode
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioParam
import dev.jordond.filmstrip.webcodecs.internal.interop.BaseAudioContext
import dev.jordond.filmstrip.webcodecs.internal.interop.Float32Array
import dev.jordond.filmstrip.webcodecs.internal.interop.InputAudioTrack
import dev.jordond.filmstrip.webcodecs.internal.interop.MediabunnyIterator
import dev.jordond.filmstrip.webcodecs.internal.interop.OfflineAudioContext
import dev.jordond.filmstrip.webcodecs.internal.interop.WrappedAudioBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.asDouble
import dev.jordond.filmstrip.webcodecs.internal.interop.await
import dev.jordond.filmstrip.webcodecs.internal.interop.toFloat32Array
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.toDuration

internal object BrowserAudioMix {
  suspend fun mixInto(
    tracks: List<ResolvedTrack>,
    format: AudioFormat,
    duration: Duration,
    sources: SourceCache,
    window: Duration = WINDOW,
    decoded: DecodeCache = DecodeCache(),
    mixEffects: List<ResolvedAudioEffect> = emptyList(),
    sink: suspend (AudioBuffer) -> Unit,
  ) {
    val peak = peakBytes(tracks, format, duration, window)
    if (peak > MAX_MIX_BYTES) throw BrowserExportFailure(tooLarge(peak))

    val total = frames(duration, format.sampleRate)
    val windowFrames = frames(window, format.sampleRate)
    val windows = MixWindows(format, sources, origin = 0, decoded = decoded)

    try {
      var start = 0
      while (start < total) {
        currentCoroutineContext().ensureActive()

        val length = minOf(windowFrames, total - start)
        windows.render(tracks, mixEffects, start, length)?.let { sink(it) }
        start += length
      }
      while (true) {
        sink(windows.drain() ?: break)
      }
    } finally {
      windows.close()
    }
  }

  internal suspend fun place(
    placed: Placed,
    span: MixSpan,
    sources: SourceCache,
    decoded: DecodeCache,
    stretches: MutableMap<Pass, ClipStretch>,
  ) {
    val clip = placed.clip
    if (clip.gain.peak <= 0f) return

    val offset = placed.offset.seconds()
    val period = clip.outputDuration.seconds()
    if (period <= 0.0 || span.to <= offset) return

    val audioTrack = sources.open(clip.source)?.audioTrack(clip.audioTrack) ?: return
    val start = maxOf(offset, span.from)
    val end = minOf(offset + period, span.to)
    if (end <= start) return

    val whole = offset >= span.from && offset + period <= span.to
    val slice =
      if (whole) {
        DecodeCache.Slice(clip.source, clip.audioTrack?.id, clip.start.seconds(), clip.end.seconds(), clip.speed)
      } else {
        DecodeCache.Slice(
          clip.source,
          clip.audioTrack?.id,
          clip.sourceTimeAt(start.asDuration()).seconds(),
          clip.sourceTimeAt(end.asDuration()).seconds(),
          clip.speed,
        )
      }
    val buffer =
      if (clip.speed.constantFactor == 1.0 && clip.audioEffects.isEmpty()) {
        decoded.of(slice) { decode(audioTrack, slice.fromSeconds, slice.toSeconds, span.context) }
      } else {
        stretched(placed, audioTrack, span, start, end, slice, whole, decoded, stretches)
      }
    if (buffer == null) return
    val curve = curveFor(clip.gain, (start - offset).asDuration(), (end - start).asDuration())
    schedule(span.context, buffer, curve, start - span.from)
  }

  private suspend fun stretched(
    placed: Placed,
    audioTrack: InputAudioTrack,
    span: MixSpan,
    start: Double,
    end: Double,
    slice: DecodeCache.Slice,
    whole: Boolean,
    decoded: DecodeCache,
    stretches: MutableMap<Pass, ClipStretch>,
  ): AudioBuffer? {
    if (end <= span.audibleFrom) return null
    val clip = placed.clip
    val pass = placed.pass
    if (whole) {
      stretches.remove(pass)?.close()
      val fresh: suspend () -> AudioBuffer? = {
        val stretch = ClipStretch.of(clip, placed.offset, audioTrack)
        try {
          stretch.between(placed.offset, placed.offset + clip.outputDuration)?.toBuffer(span.context)
        } finally {
          stretch.close()
        }
      }
      return if (clip.audioEffects.isEmpty()) decoded.of(slice, fresh) else fresh()
    }
    val stretch =
      stretches[pass]
        ?: ClipStretch.of(clip, maxOf(placed.offset, span.opens), audioTrack, PAD).also { stretches[pass] = it }
    stretch.adopt(clip.audioEffects)
    val audio = stretch.between(start.asDuration(), end.asDuration())
    if (end >= placed.offset.seconds() + clip.outputDuration.seconds()) stretches.remove(pass)?.close()
    return audio?.toBuffer(span.context)
  }

  internal fun curveFor(
    gain: ResolvedGain,
    elapsed: Duration,
    length: Duration,
  ): ResolvedGain {
    if (gain.isConstant) return gain
    return gain.window(elapsed, length)
  }

  private fun automate(
    param: AudioParam,
    curve: ResolvedGain,
    atSeconds: Double,
  ) {
    var held = curve.gainAt(Duration.ZERO)
    param.setValueAtTime(held, atSeconds)
    curve.segments.forEach { segment ->
      if (segment.startGain != held) param.setValueAtTime(segment.startGain, atSeconds + segment.start.seconds())
      val at = atSeconds + segment.end.seconds()
      if (segment.isFlat) {
        param.setValueAtTime(segment.endGain, at)
      } else {
        param.linearRampToValueAtTime(segment.endGain, at)
      }
      held = segment.endGain
    }
  }

  internal fun schedule(
    context: BaseAudioContext,
    buffer: AudioBuffer,
    gain: ResolvedGain,
    offsetSeconds: Double,
    into: AudioNode = context.destination,
  ): AudioBufferSourceNode {
    val gainNode = context.createGain()
    val constant = gain.constant
    if (constant != null) {
      gainNode.gain.value = constant
    } else {
      automate(gainNode.gain, gain, offsetSeconds)
    }
    gainNode.connect(into)

    val source = context.createBufferSource()
    source.buffer = buffer
    source.connect(gainNode)
    source.start(offsetSeconds)
    return source
  }

  internal fun withoutLead(
    context: OfflineAudioContext,
    rendered: AudioBuffer,
    lead: Int,
    length: Int,
  ): AudioBuffer {
    val trimmed = context.createBuffer(rendered.numberOfChannels, length, rendered.sampleRate)
    for (channel in 0 until rendered.numberOfChannels) {
      val samples = Float32Array(length)
      rendered.copyFromChannel(samples, channel, lead)
      trimmed.copyToChannel(samples, channel, 0)
    }
    return trimmed
  }

  internal suspend fun decode(
    audioTrack: InputAudioTrack,
    startSeconds: Double,
    endSeconds: Double,
    context: BaseAudioContext,
    open: () -> MediabunnyIterator<WrappedAudioBuffer> = {
      AudioBufferSink(audioTrack).buffers(startSeconds, endSeconds)
    },
  ): AudioBuffer? {
    val sampleRate = audioTrack.getSampleRate().await().asDouble()
    val channels = audioTrack.getNumberOfChannels().await().asDouble()
    val channelCount = channels.toInt()
    val frames = bufferFrames(audioFramesOf(endSeconds - startSeconds, sampleRate.toInt()))
    val buffer = context.createBuffer(channelCount, frames, sampleRate.toFloat())

    val stream = PulledStream(open(), audioTrack.decoderSite()) {}
    var decoded = false
    try {
      while (true) {
        val wrapped = stream.next() ?: break
        decoded = true
        val startInChannel = ((wrapped.timestamp - startSeconds) * sampleRate).roundToInt().coerceIn(0, frames - 1)
        for (channel in 0 until channelCount) {
          buffer.copyToChannel(wrapped.buffer.getChannelData(channel), channel, startInChannel)
        }
      }
    } finally {
      stream.close()
    }
    return if (decoded) buffer else null
  }

  fun peakBytes(
    tracks: List<ResolvedTrack>,
    format: AudioFormat,
    duration: Duration,
    window: Duration = WINDOW,
  ): Long {
    val reach = minOf(window + PAD, duration)
    val sounding = tracks.map { track -> track.clips.filter { it.gain.peak > 0f } }
    val shared = sounding.flatten().distinctByTrim().sumOf { bytesOf(it, reach) }
    val cutByAnEdge =
      sounding.sumOf { clips ->
        val distinct = clips.distinctByTrim().size
        val extra = minOf(clips.size, distinct + WINDOW_EDGES) - distinct
        (clips.maxOfOrNull { bytesOf(it, reach) } ?: 0L) * extra
      }
    return bytesOf(minOf(window, duration), format.sampleRate, format.channelCount) + shared + cutByAnEdge
  }

  fun tooLarge(peak: Long): String =
    "This export's audio needs ${megabytes(peak)} to mix, past the ${megabytes(MAX_MIX_BYTES)} the " +
      "browser mixer holds at once. Fewer overlapping audio tracks, or shorter clips on them, both " +
      "bring it down."

  internal fun frames(
    duration: Duration,
    sampleRate: Int,
  ): Int = bufferFrames(audioFramesOf(duration, sampleRate))

  private fun bufferFrames(frames: Long): Int = frames.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

  internal fun placed(tracks: List<ResolvedTrack>): List<Placed> =
    tracks.flatMapIndexed { track, laid -> laid.clips.mapIndexed { index, clip -> Placed(clip, track, index) } }

  private fun bytesOf(
    duration: Duration,
    sampleRate: Int,
    channelCount: Int,
  ): Long = (duration.seconds() * sampleRate).toLong() * channelCount * BYTES_PER_SAMPLE

  private fun bytesOf(
    clip: ResolvedClip,
    reach: Duration,
  ): Long {
    val audio = clip.audioTrack?.track ?: return 0L
    val length = minOf(clip.speed.outputLength, reach)
    return bytesOf(length, audio.sampleRate, audio.channelCount)
  }

  private fun List<ResolvedClip>.distinctByTrim(): List<ResolvedClip> =
    distinctBy { clip ->
      if (clip.audioEffects.isNotEmpty()) {
        clip
      } else {
        DecodeCache.Slice(clip.source, clip.audioTrack?.id, clip.start.seconds(), clip.end.seconds(), clip.speed)
      }
    }

  private fun megabytes(bytes: Long): String = "${bytes / BYTES_PER_MEGABYTE} MB"

  internal fun Duration.seconds(): Double = toDouble(DurationUnit.SECONDS)

  private fun Double.asDuration(): Duration = toDuration(DurationUnit.SECONDS)

  internal class Placed(
    val clip: ResolvedClip,
    val track: Int,
    val index: Int,
  ) {
    val offset: Duration get() = clip.span.start

    val pass: Pass
      get() = Pass(track, index, clip.source, clip.audioTrack?.id, clip.start, clip.end, offset, clip.speed)
  }

  internal class MixSpan(
    val context: OfflineAudioContext,
    val from: Double,
    val audibleFrom: Double,
    val to: Double,
    val opens: Duration,
  )

  const val MAX_MIX_BYTES: Long = 512L * 1024 * 1024

  val WINDOW = 30.seconds

  val PAD = 100.milliseconds

  private const val BYTES_PER_SAMPLE = 4L
  private const val BYTES_PER_MEGABYTE = 1024L * 1024

  private const val WINDOW_EDGES = 2
}
