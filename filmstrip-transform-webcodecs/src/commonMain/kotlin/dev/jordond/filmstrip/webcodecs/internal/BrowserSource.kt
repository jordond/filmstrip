@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.internal.awaitCatching
import dev.jordond.filmstrip.internal.sampleTableOverrunOf
import dev.jordond.filmstrip.isJsForeignFailure
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.audioTrackIdOf
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.movieAudioTrackIdsOf
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.PROBE_DEADLINE_BASE
import dev.jordond.filmstrip.transform.internal.ProbeOperation
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedAudioTrack
import dev.jordond.filmstrip.webcodecs.internal.failure.decoderSite
import dev.jordond.filmstrip.webcodecs.internal.interop.ALL_FORMATS
import dev.jordond.filmstrip.webcodecs.internal.interop.ArrayBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioSampleSink
import dev.jordond.filmstrip.webcodecs.internal.interop.BufferSource
import dev.jordond.filmstrip.webcodecs.internal.interop.EncodedPacket
import dev.jordond.filmstrip.webcodecs.internal.interop.EncodedPacketSink
import dev.jordond.filmstrip.webcodecs.internal.interop.Input
import dev.jordond.filmstrip.webcodecs.internal.interop.InputAudioTrack
import dev.jordond.filmstrip.webcodecs.internal.interop.InputVideoTrack
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.UrlSource
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoDecoder
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSampleSink
import dev.jordond.filmstrip.webcodecs.internal.interop.asDouble
import dev.jordond.filmstrip.webcodecs.internal.interop.asString
import dev.jordond.filmstrip.webcodecs.internal.interop.audioTrackList
import dev.jordond.filmstrip.webcodecs.internal.interop.await
import dev.jordond.filmstrip.webcodecs.internal.interop.awaitOwned
import dev.jordond.filmstrip.webcodecs.internal.interop.firstVideoTrack
import dev.jordond.filmstrip.webcodecs.internal.interop.jsCopyWith
import dev.jordond.filmstrip.webcodecs.internal.interop.toUint8Array
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.DurationUnit

internal class SourceVideoInfo(
  val durationUs: Double,
  val width: Int,
  val height: Int,
  val rotationDegrees: Int,
  val codec: String,
  val frameRate: Float?,
)

internal class SourceReader(
  private val input: Input,
  private val headers: () -> HeaderBytes,
  private val tenBitDeadline: Duration = PROBE_DEADLINE_BASE,
  private val firstSampleOf: suspend (VideoSampleSink) -> VideoSample? = ::firstSampleAtStart,
) {
  private var track: InputVideoTrack? = null
  private var looked = false
  private var audioTracks: List<InputAudioTrack>? = null
  private var audioTrackIds: List<AudioTrackId>? = null
  private var tenBit: Boolean? = null
  private var softwareHint = false

  suspend fun videoTrack(): InputVideoTrack? {
    if (!looked) {
      track = input.firstVideoTrack()
      looked = true
    }
    return track
  }

  suspend fun audioTrack(chosen: ResolvedAudioTrack?): InputAudioTrack? {
    chosen ?: return null
    return audioTracks().getOrNull(audioTrackIds().indexOf(chosen.id))
  }

  suspend fun audioTrackIds(): List<AudioTrackId> =
    audioTrackIds ?: run {
      val count = audioTracks().size
      if (input.getFormat().await().mimeType in MOVIE_FORMATS) {
        movieAudioTrackIdsOf(size(), headers()::read, count)
      } else {
        List(count) { ordinal -> audioTrackIdOf(isMovie = false, trackId = null, ordinal = ordinal) }
      }
    }.also { audioTrackIds = it }

  suspend fun sampleTableOverrun(): Long? {
    if (input.getFormat().await().mimeType !in MOVIE_FORMATS) return null
    return sampleTableOverrunOf(size(), headers()::read)
  }

  private suspend fun size(): Long =
    input.source
      .getSize()
      .await()
      .asDouble()
      .toLong()

  suspend fun flagsDefaultTrack(): Boolean = input.getFormat().await().mimeType in DEFAULT_FLAG_FORMATS

  suspend fun firstAudioTrack(): InputAudioTrack? = audioTracks().firstOrNull()

  suspend fun audioTracks(): List<InputAudioTrack> = audioTracks ?: input.audioTrackList().also { audioTracks = it }

  suspend fun durationUs(): Double = input.computeDuration().await().asDouble() * MICROS_PER_SECOND

  suspend fun videoInfo(): SourceVideoInfo? {
    val track = videoTrack() ?: return null
    return SourceVideoInfo(
      durationUs = track.computeDuration().await().asDouble() * MICROS_PER_SECOND,
      width =
        track
          .getDisplayWidth()
          .await()
          .asDouble()
          .toInt(),
      height =
        track
          .getDisplayHeight()
          .await()
          .asDouble()
          .toInt(),
      rotationDegrees =
        track
          .getRotation()
          .await()
          .asDouble()
          .toInt(),
      codec = track.getCodec().await()?.asString() ?: return null,
      frameRate = track.measuredFrameRate(),
    )
  }

  suspend fun readsTenBit(): Boolean = tenBit ?: probeTenBit().also { tenBit = it }

  suspend fun frames(
    startUs: Double,
    endUs: Double,
    tenBit: Boolean = false,
  ): FrameStream? {
    val track = videoTrack() ?: return null
    val sink = sinkFor(track, tenBit)
    val end = if (endUs.isFinite()) endUs / MICROS_PER_SECOND else OPEN_ENDED_SECONDS
    return FrameStream(sink.samples(startUs / MICROS_PER_SECOND, end), track.decoderSite()) { it.close() }
  }

  suspend fun sampler(tenBit: Boolean = false): FrameSampler? {
    val track = videoTrack() ?: return null
    return FrameSampler(sinkFor(track, tenBit), track.decoderSite())
  }

  suspend fun syncNeighbours(ask: KeyAsk): SyncNeighbours? {
    val track = videoTrack() ?: return null
    val sink = EncodedPacketSink(track)
    val last = sink.keyAtOrBefore(ask.at)
    val next = (if (last == null) sink.getFirstKeyPacket() else sink.getNextKeyPacket(last)).await()
    return SyncNeighbours(
      before = last?.keyTime()?.takeIf { it >= ask.from && it <= ask.at },
      after = next?.keyTime()?.takeIf { it > ask.at && it <= ask.to },
    )
  }

  suspend fun syncSampleAtOrBefore(cut: Duration): Duration? {
    val track = videoTrack() ?: return null
    return EncodedPacketSink(track).keyAtOrBefore(cut)?.keyTime()?.takeIf { it <= cut }
  }

  private suspend fun EncodedPacketSink.keyAtOrBefore(at: Duration): EncodedPacket? =
    getKeyPacket(at.toDouble(DurationUnit.SECONDS)).await()

  suspend fun samples(
    startUs: Double,
    endUs: Double,
  ): SampleStream? {
    val track = firstAudioTrack() ?: return null
    val sink = AudioSampleSink(track)
    val end = if (endUs.isFinite()) endUs / MICROS_PER_SECOND else OPEN_ENDED_SECONDS
    return SampleStream(sink.samples(startUs / MICROS_PER_SECOND, end), track.decoderSite()) { it.close() }
  }

  fun close() {
    input.dispose()
  }

  private suspend fun sinkFor(
    track: InputVideoTrack,
    tenBit: Boolean,
  ): VideoSampleSink {
    if (!tenBit) return VideoSampleSink(track)
    readsTenBit()
    return if (softwareHint) softwareSink(track) ?: VideoSampleSink(track) else VideoSampleSink(track)
  }

  private suspend fun probeTenBit(): Boolean {
    val track = videoTrack() ?: return false
    if (softwareDecodes(track) && yieldsTenBit { softwareSink(track) }) {
      softwareHint = true
      return true
    }
    softwareHint = false
    return yieldsTenBit { VideoSampleSink(track) }
  }

  private suspend fun softwareDecodes(track: InputVideoTrack): Boolean {
    val config = track.getDecoderConfig().await() ?: return false
    return awaitCatching {
      VideoDecoder
        .isConfigSupported(jsCopyWith(config, HARDWARE_ACCELERATION, SOFTWARE_HINT))
        .await()
        .supported
    }.getOrDefault(false)
  }

  private fun softwareSink(track: InputVideoTrack): VideoSampleSink? =
    runCatching {
      VideoSampleSink(track, JsOptions().put(HARDWARE_ACCELERATION, SOFTWARE_HINT).build())
    }.getOrNull()

  private suspend fun yieldsTenBit(open: () -> VideoSampleSink?): Boolean {
    val read =
      withContext(Dispatchers.Default) {
        withTimeoutOrNull(
          tenBitDeadline,
        ) { SampleRead(awaitCatching { open()?.let { firstSampleOf(it) } }.getOrNull()) }
      } ?: throw ProbeExpired(probeTimedOut(ProbeOperation.TEN_BIT_READ, tenBitDeadline))
    val sample = read.sample ?: return false
    return try {
      sample.format?.asString() == TEN_BIT_FORMAT
    } finally {
      sample.close()
    }
  }

  private class SampleRead(
    val sample: VideoSample?,
  )

  companion object {
    fun of(
      source: MediaSource,
      tenBitDeadline: Duration = PROBE_DEADLINE_BASE,
      firstSampleOf: suspend (VideoSampleSink) -> VideoSample? = ::firstSampleAtStart,
    ): SourceReader? {
      val headers: () -> HeaderBytes =
        when (val arm = source) {
          is MediaSource.Uri -> {
            { headerBytesOf(arm.uri) }
          }
          is MediaSource.Bytes -> {
            { headerBytesOf(arm.unsafeBytes()) }
          }
          is MediaSource.Path, is MediaSource.Image, is MediaSource.Solid -> {
            return null
          }
        }
      val input = inputOf(source) ?: return null
      return SourceReader(input, headers, tenBitDeadline, firstSampleOf)
    }

    private fun inputOf(source: MediaSource): Input? =
      try {
        when (val arm = source) {
          is MediaSource.Uri -> Input(inputOptions(UrlSource(arm.uri)))
          is MediaSource.Bytes -> Input(inputOptions(BufferSource(arm.unsafeBytes().toUint8Array())))
          is MediaSource.Path, is MediaSource.Image, is MediaSource.Solid -> null
        }
      } catch (refused: Throwable) {
        if (!refused.isJsForeignFailure()) throw refused
        null
      }

    fun ofBuffer(buffer: ArrayBuffer): SourceReader =
      SourceReader(Input(inputOptions(BufferSource(buffer))), { headerBytesOf(buffer) })

    private fun inputOptions(backing: JsAny): JsAny =
      JsOptions()
        .put("source", backing)
        .put("formats", ALL_FORMATS)
        .build()
  }
}

private suspend fun firstSampleAtStart(sink: VideoSampleSink): VideoSample? =
  sink.getSample(0.0).awaitOwned { it?.close() }

private val MOVIE_FORMATS = setOf("video/mp4", "video/quicktime")

private val DEFAULT_FLAG_FORMATS = MOVIE_FORMATS + setOf("video/x-matroska", "video/webm")

internal class SourceCache(
  private val opener: (MediaSource) -> SourceReader? = { SourceReader.of(it) },
) {
  private val readers = mutableMapOf<MediaSource, SourceReader>()

  fun open(source: MediaSource): SourceReader? {
    readers[source]?.let { return it }
    return opener(source)?.also { readers[source] = it }
  }

  fun close() {
    readers.values.forEach { it.close() }
    readers.clear()
  }
}

internal fun unreadableMessage(source: MediaSource): String = "The browser could not read ${source.describe()}."

internal fun unreadableSource(source: MediaSource): FilmstripError.SourceUnreadable =
  FilmstripError.SourceUnreadable(source.describe(), UNREADABLE_REASON)

private const val UNREADABLE_REASON =
  "A browser reads URLs and in-memory bytes. A path has no meaning here, and a file has to be " +
    "loaded by the page first."

internal const val MICROS_PER_SECOND = 1_000_000.0

internal const val TEN_BIT_FORMAT: String = "I420P10"

private const val HARDWARE_ACCELERATION = "hardwareAcceleration"
private const val SOFTWARE_HINT = "prefer-software"

internal const val OPEN_ENDED_SECONDS = 1e12

internal suspend fun InputVideoTrack.measuredFrameRate(): Float? {
  val stats = computePacketStats(FRAME_RATE_SAMPLE_PACKETS).await()
  if (stats.packetCount < 2) return null
  val rate = stats.averagePacketRate
  return if (rate > 0.0 && rate.isFinite()) rate.toFloat() else null
}

private const val FRAME_RATE_SAMPLE_PACKETS = 120

private fun EncodedPacket.keyTime(): Duration = (timestamp * MICROS_PER_SECOND).roundToLong().microseconds
