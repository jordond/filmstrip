@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.SourceProber
import dev.jordond.filmstrip.internal.SourceRead
import dev.jordond.filmstrip.internal.awaitCatching
import dev.jordond.filmstrip.internal.frameRateOf
import dev.jordond.filmstrip.internal.missingVideoDecoder
import dev.jordond.filmstrip.internal.noVideoDecoder
import dev.jordond.filmstrip.internal.truncatedSource
import dev.jordond.filmstrip.internal.undecodableSource
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.audioLanguageOf
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.displaySizeOf
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.PROBE_DEADLINE_BASE
import dev.jordond.filmstrip.transform.internal.ProbeOperation
import dev.jordond.filmstrip.webcodecs.internal.interop.DecoderStart
import dev.jordond.filmstrip.webcodecs.internal.interop.EncodedPacketSink
import dev.jordond.filmstrip.webcodecs.internal.interop.InputAudioTrack
import dev.jordond.filmstrip.webcodecs.internal.interop.InputVideoTrack
import dev.jordond.filmstrip.webcodecs.internal.interop.Rational
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoDecoder
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSampleSink
import dev.jordond.filmstrip.webcodecs.internal.interop.asDouble
import dev.jordond.filmstrip.webcodecs.internal.interop.asString
import dev.jordond.filmstrip.webcodecs.internal.interop.await
import dev.jordond.filmstrip.webcodecs.internal.interop.awaitOwned
import dev.jordond.filmstrip.webcodecs.internal.interop.videoDecoderStarts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class BrowserProber(
  private val deadline: Duration = PROBE_DEADLINE_BASE,
  private val firstSample: suspend (InputVideoTrack) -> VideoSample? = ::firstSampleOf,
  private val decoderStarts: suspend (JsAny, Duration) -> DecoderStart = ::videoDecoderStarts,
) : SourceProber {
  override suspend fun read(source: MediaSource): SourceRead {
    val reader = SourceReader.of(source) ?: return SourceRead.Failed(unreadableSource(source))
    return try {
      awaitCatching { reader.sampleTableOverrun() }.getOrNull()?.let { missing ->
        return SourceRead.Failed(truncatedSource(source.describe(), missing))
      }
      val info = awaitCatching { readInfo(reader, fileBytes = null) }.getOrNull()
      val track = awaitCatching { reader.videoTrack() }.getOrNull()
      when (track?.let { firstFrameOf(it) }) {
        FirstFrame.NoDecoder -> {
          val codec = awaitCatching { track.getCodec().await()?.asString() }.getOrNull()
          info?.let { noVideoDecoder(it, codec) } ?: SourceRead.Failed(missingVideoDecoder(codec))
        }
        FirstFrame.Damaged -> {
          SourceRead.Failed(undecodableSource(source.describe()))
        }
        FirstFrame.SampleExpired -> {
          SourceRead.Failed(probeTimedOut(ProbeOperation.FIRST_FRAME_DECODE, deadline))
        }
        FirstFrame.DecoderStartExpired -> {
          SourceRead.Failed(probeTimedOut(ProbeOperation.DECODER_START, deadline))
        }
        FirstFrame.Decodes, null -> {
          info?.let { SourceRead.Read(it) } ?: SourceRead.Failed(unreadableSource(source))
        }
      }
    } finally {
      reader.close()
    }
  }

  private suspend fun firstFrameOf(track: InputVideoTrack): FirstFrame {
    val config = awaitCatching { track.getDecoderConfig().await() }.getOrNull() ?: return FirstFrame.NoDecoder
    val supported = awaitCatching { VideoDecoder.isConfigSupported(config).await().supported }.getOrDefault(false)
    if (!supported) return FirstFrame.NoDecoder
    val read =
      withContext(Dispatchers.Default) {
        withTimeoutOrNull(deadline) { SampleRead(awaitCatching { firstSample(track) }.getOrNull()) }
      }
    if (read == null) return FirstFrame.SampleExpired
    val sample = read.sample
    if (sample != null) {
      sample.close()
      return FirstFrame.Decodes
    }
    return when (awaitCatching { decoderStarts(config, deadline) }.getOrDefault(DecoderStart.Refused)) {
      DecoderStart.Started -> FirstFrame.Damaged
      DecoderStart.Refused -> FirstFrame.NoDecoder
      DecoderStart.Expired -> FirstFrame.DecoderStartExpired
    }
  }

  private class SampleRead(
    val sample: VideoSample?,
  )

  private enum class FirstFrame { Decodes, Damaged, NoDecoder, SampleExpired, DecoderStartExpired }

  suspend fun probe(file: EncodedFile): MediaInfo? {
    val reader = file.reader()
    return try {
      awaitCatching { readInfo(reader, file.byteLength.toLong()) }.getOrNull()
    } finally {
      reader.close()
    }
  }

  private suspend fun readInfo(
    reader: SourceReader,
    fileBytes: Long?,
  ): MediaInfo? {
    val durationUs = reader.durationUs()
    val bitrate =
      fileBytes?.takeIf { durationUs > 0 }?.let {
        Bitrate(
          (it * BITS_PER_BYTE * MICROS_PER_SECOND / durationUs).toLong(),
        )
      }
    val video = reader.videoTrack()?.toTrackInfo(bitrate)
    val ids = reader.audioTrackIds()
    val flagged = reader.flagsDefaultTrack()
    val audio =
      reader.audioTracks().mapIndexedNotNull { ordinal, track ->
        track.toTrackInfo(ids[ordinal], if (video == null && ordinal == 0) bitrate else null, flagged)
      }
    if (video == null && audio.isEmpty()) return null

    return MediaInfo(
      duration = durationUs.microseconds,
      video = video,
      audioTracks = audio,
      isExportable = true,
    )
  }

  private suspend fun InputVideoTrack.toTrackInfo(bitrate: Bitrate?): VideoTrackInfo? {
    val codec = getCodec().await()?.asString() ?: return null
    val trackCodec = trackCodecOf(codec)
    val coded = Size(getCodedWidth().await().asDouble().toInt(), getCodedHeight().await().asDouble().toInt())
    val rotation = getRotation().await().asDouble().toInt()
    val pixelAspect = getPixelAspectRatio().await().toFloat()
    val space = getColorSpace().await()
    val bitDepth =
      when (trackCodec.kind) {
        CodecKind.Hevc -> hevcBitDepth(getCodecParameterString().await()?.asString())
        CodecKind.H264,
        CodecKind.Vp8,
        CodecKind.Vp9,
        CodecKind.Av1,
        CodecKind.Aac,
        CodecKind.Opus,
        CodecKind.Vorbis,
        CodecKind.Flac,
        CodecKind.Mp3,
        CodecKind.Pcm,
        CodecKind.Other,
        -> null
      }
    return VideoTrackInfo(
      codedSize = coded,
      displaySize = displaySizeOf(coded, rotation, pixelAspect),
      rotationDegrees = rotation,
      pixelAspectRatio = pixelAspect,
      frameRate = measuredFrameRate()?.let { frameRateOf(it.toDouble()) },
      codec = trackCodec,
      bitDepth = bitDepth,
      colorSpace = space.primaries?.asString().toColorSpace(),
      hdrTransfer = space.transfer?.asString().toHdrTransfer(),
      bitrate = bitrate,
      hasAlpha = canBeTransparent().await().toBoolean(),
    )
  }

  private suspend fun InputAudioTrack.toTrackInfo(
    id: AudioTrackId,
    bitrate: Bitrate?,
    flagged: Boolean,
  ): AudioTrackInfo? {
    val codec = getCodec().await()?.asString() ?: return null
    return AudioTrackInfo(
      id = id,
      codec = trackCodecOf(codec),
      sampleRate = getSampleRate().await().asDouble().toInt(),
      channelCount = getNumberOfChannels().await().asDouble().toInt(),
      bitrate = bitrate,
      language = audioLanguageOf(getLanguageCode().await().asString()),
      isDefault = flagged && getDisposition().await().default,
    )
  }
}

private const val BITS_PER_BYTE = 8L

private suspend fun firstSampleOf(track: InputVideoTrack): VideoSample? {
  val key = EncodedPacketSink(track).getFirstKeyPacket().await() ?: return null
  return VideoSampleSink(track).getSample(key.timestamp).awaitOwned { it?.close() }
}

private fun hevcBitDepth(codecParameterString: String?): Int? {
  val profile =
    codecParameterString
      ?.split('.')
      ?.getOrNull(1)
      ?.trimStart('A', 'B', 'C')
      ?.toIntOrNull() ?: return null
  return when (profile) {
    1, 3 -> 8
    2 -> 10
    else -> null
  }
}

private fun Rational.toFloat(): Float = if (den == 0.0) 1f else (num / den).toFloat()

private fun String?.toColorSpace(): ColorSpace =
  when (this) {
    "bt709" -> ColorSpace.Bt709
    "bt470bg", "smpte170m" -> ColorSpace.Bt601
    "bt2020" -> ColorSpace.Bt2020
    else -> ColorSpace.Unknown
  }

private fun String?.toHdrTransfer(): HdrTransfer? =
  when (this) {
    "pq" -> HdrTransfer.Pq
    "hlg" -> HdrTransfer.Hlg
    else -> null
  }
