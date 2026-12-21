@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import dev.jordond.filmstrip.webcodecs.internal.interop.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsNumber
import kotlin.js.JsString
import kotlin.js.Promise

internal external interface InputAudioTrack : JsAny {
  fun getSampleRate(): Promise<JsNumber>

  fun getLanguageCode(): Promise<JsString>

  fun getDisposition(): Promise<TrackDisposition>

  fun getNumberOfChannels(): Promise<JsNumber>

  fun getCodec(): Promise<JsString?>

  fun getCodecParameterString(): Promise<JsString?>

  fun getDecoderConfig(): Promise<JsAny?>
}

internal external interface TrackDisposition : JsAny {
  val default: Boolean
}

internal suspend fun Input.audioTrackList(): List<InputAudioTrack> {
  val tracks = getAudioTracks().await()
  return List(tracks.length) { checkNotNull(tracks[it]) { "mediabunny listed a missing audio track" } }
}

internal suspend fun Input.firstVideoTrack(): InputVideoTrack? {
  val tracks = getVideoTracks().await()
  return if (tracks.length == 0) null else tracks[0]
}
