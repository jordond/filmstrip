@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.SourceProber
import dev.jordond.filmstrip.internal.SourceRead
import dev.jordond.filmstrip.internal.awaitCatching
import dev.jordond.filmstrip.internal.missingVideoDecoder
import dev.jordond.filmstrip.internal.noVideoDecoder
import dev.jordond.filmstrip.internal.truncatedSource
import dev.jordond.filmstrip.internal.undecodableSource
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.CodecKindArm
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

/**
 * Reads a source's metadata with mediabunny, the same demuxer the export pipeline already opens
 * the source with.
 *
 * Registered the way `FfmpegProber` is, so `Filmstrip.probe()` and every backend that asks a
 * chained prober for a web source get a real audio track and, for HEVC, a real bit depth, rather
 * than the failure core's own platform prober answers with on a target that carries no demuxer.
 *
 * A source with video has its first key frame decoded, which adds a few milliseconds to a probe and more where the
 * browser starts a hardware decoder, about 160 ms for HEVC on a Mac. A codec the browser has no decoder for is refused
 * with [missingVideoDecoder] and a frame that does not decode with [undecodableSource]. Starting a decoder to tell the
 * two apart is stopped at [deadline] and refused as [FilmstripError.TimedOut], and so is the read of the key frame.
 *
 * @param deadline How long the key frame read and the decoder start may each wait.
 * @param firstSample Reads and decodes the first key frame of a track, or answers null when there is none.
 * @param decoderStarts Starts a decoder for a config and answers how it ended within the given time.
 */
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

  // A track with no decoder config, or one this browser has no decoder for, is never decoded. A first sync sample that
  // gives no frame is damaged only once a decoder for its config is known to start, since a browser can answer a config
  // as supported and still have no decoder to run it.
  private suspend fun firstFrameOf(track: InputVideoTrack): FirstFrame {
    val config = awaitCatching { track.getDecoderConfig().await() }.getOrNull() ?: return FirstFrame.NoDecoder
    val supported = awaitCatching { VideoDecoder.isConfigSupported(config).await().supported }.getOrDefault(false)
    if (!supported) return FirstFrame.NoDecoder
    // mediabunny gives getFirstKeyPacket and getSample no abort, so a read that outlives the deadline is only
    // cancelled here. awaitOwned closes a sample that lands afterwards and the caller closes the reader, but the
    // decode underneath may still run to its end.
    // The deadline runs on the default dispatcher so it counts real time, where a test dispatcher skips its delays.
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

  /**
   * Reads what [file] carries, which is the same answer probing that file later gives.
   *
   * @return What the file carries, or null when it reads as neither video nor audio.
   */
  suspend fun probe(file: EncodedFile): MediaInfo? {
    val reader = file.reader()
    return try {
      awaitCatching { readInfo(reader, file.byteLength.toLong()) }.getOrNull()
    } finally {
      reader.close()
    }
  }

  // The bitrate is the whole file's, so it describes a track only while that track is the only one. A file carrying
  // both gives it to the video, which is the larger part of it by far, and leaves the audio's null rather than counting
  // the same bytes twice. A source read through a stream has no byte count to work from.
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
      when (trackCodec.kind.arm()) {
        CodecKindArm.Hevc -> hevcBitDepth(getCodecParameterString().await()?.asString())
        CodecKindArm.H264,
        CodecKindArm.Vp8,
        CodecKindArm.Vp9,
        CodecKindArm.Av1,
        CodecKindArm.Aac,
        CodecKindArm.Opus,
        CodecKindArm.Vorbis,
        CodecKindArm.Flac,
        CodecKindArm.Mp3,
        CodecKindArm.Pcm,
        CodecKindArm.Other,
        -> null
      }
    return VideoTrackInfo(
      codedSize = coded,
      displaySize = displaySizeOf(coded, rotation, pixelAspect),
      rotationDegrees = rotation,
      pixelAspectRatio = pixelAspect,
      frameRate = measuredFrameRate(),
      codec = trackCodec,
      bitDepth = bitDepth,
      colorSpace = space.primaries?.asString().toColorSpace(),
      hdrTransfer = space.transfer?.asString().toHdrTransfer(),
      bitrate = bitrate,
      hasAlpha = canBeTransparent().await().toBoolean(),
    )
  }

  // For an MP4 mediabunny's default disposition is the enabled flag in the track header, and for Matroska the track's
  // default flag. A track in a container with no such flag is never flagged.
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

/**
 * Bit depth for HEVC, read from the profile digit in the codecs parameter string: 1 and 3 are
 * eight-bit profiles, 2 is Main10. Every other codec has no depth findable this way, and answers
 * null here the same as it does on every other platform.
 */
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

/**
 * The fraction as a single number. A denominator of zero, which no real track reports, reads as
 * square so a bad file cannot hand back a non-finite ratio.
 */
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
