@file:JsModule("mediabunny")
@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsArray
import kotlin.js.JsBoolean
import kotlin.js.JsNumber
import kotlin.js.JsString
import kotlin.js.Promise
import kotlin.js.definedExternally

internal external val ALL_FORMATS: JsArray<JsAny>

internal external class Input(
  options: JsAny,
) : JsAny {
  fun getVideoTracks(): Promise<JsArray<InputVideoTrack>>

  fun getAudioTracks(): Promise<JsArray<InputAudioTrack>>

  fun computeDuration(): Promise<JsNumber>

  fun getFormat(): Promise<InputFormat>

  val source: InputSource

  fun dispose()
}

internal external interface InputSource : JsAny {
  fun getSize(): Promise<JsNumber>
}

internal external interface InputFormat : JsAny {
  val mimeType: String
}

internal external interface InputVideoTrack : JsAny {
  fun computeDuration(): Promise<JsNumber>

  fun getCodedWidth(): Promise<JsNumber>

  fun getCodedHeight(): Promise<JsNumber>

  fun getDisplayWidth(): Promise<JsNumber>

  fun getDisplayHeight(): Promise<JsNumber>

  fun getPixelAspectRatio(): Promise<Rational>

  fun getRotation(): Promise<JsNumber>

  fun getCodec(): Promise<JsString?>

  fun getCodecParameterString(): Promise<JsString?>

  fun getColorSpace(): Promise<VideoColorSpaceInit>

  fun canBeTransparent(): Promise<JsBoolean>

  fun computePacketStats(targetPacketCount: Int): Promise<PacketStats>

  fun getDecoderConfig(): Promise<JsAny?>
}

internal external interface Rational : JsAny {
  val num: Double

  val den: Double
}

internal external interface VideoColorSpaceInit : JsAny {
  val primaries: JsString?

  val transfer: JsString?

  val matrix: JsString?
}

internal external interface PacketStats : JsAny {
  val packetCount: Int

  val averagePacketRate: Double
}

internal external interface EncodedPacket : JsAny {
  val data: Uint8Array

  val type: JsString

  val timestamp: Double

  val duration: Double

  val byteLength: Int

  fun clone(options: JsAny): EncodedPacket
}

internal external class EncodedPacketSink(
  track: JsAny,
) : JsAny {
  fun getFirstKeyPacket(): Promise<EncodedPacket?>

  fun getFirstPacket(options: JsAny = definedExternally): Promise<EncodedPacket?>

  fun getKeyPacket(timestamp: Double): Promise<EncodedPacket?>

  fun getNextKeyPacket(packet: EncodedPacket): Promise<EncodedPacket?>

  fun getNextPacket(
    packet: EncodedPacket,
    options: JsAny = definedExternally,
  ): Promise<EncodedPacket?>

  fun packets(
    startPacket: EncodedPacket? = definedExternally,
    endPacket: EncodedPacket? = definedExternally,
  ): MediabunnyIterator<EncodedPacket>
}

internal external interface MediabunnyIterator<T : JsAny> : JsAny {
  fun next(): Promise<MediabunnyStep<T>>

  fun `return`(value: JsAny?): Promise<MediabunnyStep<T>>
}

internal external interface MediabunnyStep<T : JsAny> : JsAny {
  val done: Boolean

  val value: T?
}

internal external class VideoSampleSink : JsAny {
  constructor(videoTrack: InputVideoTrack)

  constructor(videoTrack: InputVideoTrack, options: JsAny)

  fun samples(
    startTimestamp: Double,
    endTimestamp: Double,
  ): MediabunnyIterator<VideoSample>

  fun getSample(timestamp: Double): Promise<VideoSample?>
}

internal external class VideoSample(
  data: JsAny,
  init: JsAny,
) : JsAny {
  val format: JsString?

  val microsecondTimestamp: Double

  val microsecondDuration: Double

  val codedWidth: Int

  val codedHeight: Int

  fun toVideoFrame(): VideoFrame

  fun allocationSize(options: JsAny): Int

  fun copyTo(
    destination: JsAny,
    options: JsAny,
  ): Promise<JsArray<PlaneLayout>>

  fun close()
}

internal external class AudioSampleSink(
  audioTrack: InputAudioTrack,
) : JsAny {
  fun samples(
    startTimestamp: Double,
    endTimestamp: Double,
  ): MediabunnyIterator<AudioSample>
}

internal external class AudioSample(
  init: JsAny,
) : JsAny {
  val microsecondTimestamp: Double

  val microsecondDuration: Double

  val sampleRate: Int

  val numberOfFrames: Int

  val numberOfChannels: Int

  fun toAudioBuffer(): AudioBuffer

  fun close()
}

internal external interface WrappedAudioBuffer : JsAny {
  val buffer: AudioBuffer

  val timestamp: Double

  val duration: Double
}

internal external class AudioBufferSink(
  audioTrack: InputAudioTrack,
) : JsAny {
  fun getBuffer(timestamp: Double): Promise<WrappedAudioBuffer?>

  fun buffers(
    startTimestamp: Double,
    endTimestamp: Double,
  ): MediabunnyIterator<WrappedAudioBuffer>
}

internal external class BufferSource(
  buffer: JsAny,
) : JsAny

internal external class UrlSource(
  url: String,
) : JsAny
