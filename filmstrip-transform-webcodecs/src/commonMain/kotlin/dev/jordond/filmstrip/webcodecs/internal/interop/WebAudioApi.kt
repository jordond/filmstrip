@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise
import kotlin.js.definedExternally

internal external interface BaseAudioContext : JsAny {
  val destination: AudioDestinationNode

  val sampleRate: Float

  val currentTime: Double

  fun createGain(): GainNode

  fun createBufferSource(): AudioBufferSourceNode

  fun createBuffer(
    numberOfChannels: Int,
    length: Int,
    sampleRate: Float,
  ): AudioBuffer
}

internal external class OfflineAudioContext(
  numberOfChannels: Int,
  length: Int,
  sampleRate: Float,
) : BaseAudioContext {
  override val destination: AudioDestinationNode

  override val sampleRate: Float

  override val currentTime: Double

  override fun createGain(): GainNode

  override fun createBufferSource(): AudioBufferSourceNode

  override fun createBuffer(
    numberOfChannels: Int,
    length: Int,
    sampleRate: Float,
  ): AudioBuffer

  fun startRendering(): Promise<AudioBuffer>
}

internal external class AudioContext : BaseAudioContext {
  override val destination: AudioDestinationNode

  override val sampleRate: Float

  override val currentTime: Double

  override fun createGain(): GainNode

  override fun createBufferSource(): AudioBufferSourceNode

  override fun createBuffer(
    numberOfChannels: Int,
    length: Int,
    sampleRate: Float,
  ): AudioBuffer

  val state: String

  fun resume(): Promise<JsAny?>

  fun close(): Promise<JsAny?>

  fun addEventListener(
    type: String,
    listener: () -> Unit,
  )

  fun removeEventListener(
    type: String,
    listener: () -> Unit,
  )
}

internal external interface AudioBuffer : JsAny {
  val sampleRate: Float

  val length: Int

  val duration: Double

  val numberOfChannels: Int

  fun getChannelData(channel: Int): Float32Array

  fun copyToChannel(
    source: Float32Array,
    channelNumber: Int,
    startInChannel: Int? = definedExternally,
  )

  fun copyFromChannel(
    destination: Float32Array,
    channelNumber: Int,
    startInChannel: Int? = definedExternally,
  )
}

internal external interface AudioNode : JsAny {
  fun connect(destination: AudioNode): AudioNode

  fun disconnect()
}

internal external interface AudioParam : JsAny {
  var value: Float

  fun setValueAtTime(
    value: Float,
    atSeconds: Double,
  ): AudioParam

  fun linearRampToValueAtTime(
    value: Float,
    atSeconds: Double,
  ): AudioParam
}

internal external interface GainNode : AudioNode {
  val gain: AudioParam
}

internal external interface AudioBufferSourceNode : AudioNode {
  var buffer: AudioBuffer?

  var loop: Boolean

  var loopStart: Double

  var loopEnd: Double

  fun start(
    whenSeconds: Double,
    offsetSeconds: Double? = definedExternally,
    durationSeconds: Double? = definedExternally,
  )

  fun stop(whenSeconds: Double? = definedExternally)
}

internal external interface AudioDestinationNode : AudioNode
