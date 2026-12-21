@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.audio

import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBuffer
import kotlin.js.ExperimentalWasmJsInterop

internal class DecodeCache {
  private val buffers = mutableMapOf<Slice, AudioBuffer?>()

  var decodes: Int = 0
    private set

  suspend fun of(
    slice: Slice,
    decode: suspend () -> AudioBuffer?,
  ): AudioBuffer? {
    if (slice !in buffers) {
      decodes++
      buffers[slice] = decode()
    }
    return buffers[slice]
  }

  fun clear(): Unit = buffers.clear()

  internal data class Slice(
    val source: MediaSource,
    val track: AudioTrackId?,
    val fromSeconds: Double,
    val toSeconds: Double,
    val speed: SpeedSteps? = null,
  )
}
