@file:JsModule("mediabunny")
@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise
import kotlin.js.definedExternally

internal external class Output(
  options: JsAny,
) : JsAny {
  fun addVideoTrack(
    source: JsAny,
    metadata: JsAny,
  )

  fun addAudioTrack(
    source: JsAny,
    metadata: JsAny,
  )

  fun start(): Promise<JsAny?>

  fun finalize(): Promise<JsAny?>

  fun cancel(): Promise<JsAny?>
}

internal external class VideoSampleSource(
  encodingConfig: JsAny,
) : JsAny {
  fun add(videoSample: VideoSample): Promise<JsAny?>

  fun add(
    videoSample: VideoSample,
    encodeOptions: JsAny,
  ): Promise<JsAny?>
}

internal external class EncodedVideoPacketSource(
  codec: String,
) : JsAny {
  fun add(
    packet: EncodedPacket,
    meta: JsAny? = definedExternally,
  ): Promise<JsAny?>
}

internal external class EncodedAudioPacketSource(
  codec: String,
) : JsAny {
  fun add(
    packet: EncodedPacket,
    meta: JsAny? = definedExternally,
  ): Promise<JsAny?>
}

internal external class AudioSampleSource(
  encodingConfig: JsAny,
) : JsAny {
  fun add(audioSample: AudioSample): Promise<JsAny?>
}

internal external class AudioBufferSource(
  encodingConfig: JsAny,
) : JsAny {
  fun add(audioBuffer: AudioBuffer): Promise<JsAny?>
}

internal external class Quality(
  options: JsAny,
) : JsAny

internal external class BufferTarget : JsAny {
  val buffer: ArrayBuffer?
}

internal external class Mp4OutputFormat : JsAny

internal external class MovOutputFormat : JsAny

internal external class WebMOutputFormat : JsAny
