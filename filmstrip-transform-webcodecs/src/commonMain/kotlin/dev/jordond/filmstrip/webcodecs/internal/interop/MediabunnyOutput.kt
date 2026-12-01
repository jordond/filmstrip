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

/**
 * The file being written.
 */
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

/**
 * Encodes raw frames and muxes them. [add] resolves once the encoder and the writer are ready for
 * another frame, which is the backpressure the pipeline waits on.
 */
internal external class VideoSampleSource(
  encodingConfig: JsAny,
) : JsAny {
  fun add(videoSample: VideoSample): Promise<JsAny?>

  fun add(
    videoSample: VideoSample,
    encodeOptions: JsAny,
  ): Promise<JsAny?>
}

/**
 * The most basic video source: pipes already-encoded packets straight into the output, for a
 * stream copy.
 */
internal external class EncodedVideoPacketSource(
  codec: String,
) : JsAny {
  /**
   * [meta] carries the decoder config, required on the first call and ignored after. Left at its
   * default once it is no longer needed: mediabunny checks `!== undefined`, so a call that names
   * the argument as `null` fails validation where an omitted argument would not.
   */
  fun add(
    packet: EncodedPacket,
    meta: JsAny? = definedExternally,
  ): Promise<JsAny?>
}

/**
 * The most basic audio source: pipes already-encoded packets straight into the output, for a
 * stream copy.
 */
internal external class EncodedAudioPacketSource(
  codec: String,
) : JsAny {
  /**
   * [meta] carries the decoder config, required on the first call and ignored after. Left at its
   * default once it is no longer needed: mediabunny checks `!== undefined`, so a call that names
   * the argument as `null` fails validation where an omitted argument would not.
   */
  fun add(
    packet: EncodedPacket,
    meta: JsAny? = definedExternally,
  ): Promise<JsAny?>
}

/**
 * Encodes raw audio samples and muxes them.
 */
internal external class AudioSampleSource(
  encodingConfig: JsAny,
) : JsAny {
  fun add(audioSample: AudioSample): Promise<JsAny?>
}

/**
 * Encodes Web Audio [AudioBuffer]s and muxes them.
 */
internal external class AudioBufferSource(
  encodingConfig: JsAny,
) : JsAny {
  fun add(audioBuffer: AudioBuffer): Promise<JsAny?>
}

/**
 * A requested encoding quality, built from an explicit bitrate here.
 */
internal external class Quality(
  options: JsAny,
) : JsAny

/**
 * Collects the muxed file in memory. [buffer] is null until the output is finalized.
 */
internal external class BufferTarget : JsAny {
  val buffer: ArrayBuffer?
}

/**
 * The MP4 container.
 */
internal external class Mp4OutputFormat : JsAny

/**
 * The QuickTime container.
 */
internal external class MovOutputFormat : JsAny

/**
 * The WebM container, for VP9.
 */
internal external class WebMOutputFormat : JsAny
