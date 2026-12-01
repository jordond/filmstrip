@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.AudioCodecArm
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.codec.VideoCodecArm
import dev.jordond.filmstrip.geometry.Size
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsArray
import kotlin.js.JsBoolean
import kotlin.js.JsNumber
import kotlin.js.JsString
import kotlin.js.Promise

// Almost everything the browser export touches is a typed external in webMain, shared by both
// targets. What is left here is the handful of things js and wasmJs genuinely spell differently:
// writing an object literal, and copying a Kotlin array into the JavaScript heap.

/**
 * An options object, built key by key because neither target can write a JavaScript literal from
 * shared code.
 */
internal expect class JsOptions() {
  fun put(
    key: String,
    value: String,
  ): JsOptions

  fun put(
    key: String,
    value: Int,
  ): JsOptions

  fun put(
    key: String,
    value: Double,
  ): JsOptions

  fun put(
    key: String,
    value: Boolean,
  ): JsOptions

  fun put(
    key: String,
    value: JsAny?,
  ): JsOptions

  fun build(): JsAny
}

/**
 * A one-element JavaScript array, for the blob constructor.
 */
internal expect fun jsArrayOf(value: JsAny): JsArray<JsAny>

/**
 * A JavaScript array of [values], in order. The plane layout a ten-bit `VideoFrame` is built from
 * is the one call site, and it is three entries long.
 */
internal expect fun jsArrayOf(values: List<JsAny>): JsArray<JsAny>

/**
 * A shallow copy of [source] with [key] set to [value].
 *
 * A decoder config comes out of mediabunny and is asked about with a hint added to it. Copying
 * rather than writing into it leaves the object mediabunny still holds alone.
 */
internal expect fun jsCopyWith(
  source: JsAny,
  key: String,
  value: String,
): JsAny

/**
 * Copies uniform or vertex data into the JavaScript heap. Most call sites are nine floats or
 * fewer. A blurred fill's kernel weights are the one that runs long.
 */
internal expect fun FloatArray.toFloat32Array(): Float32Array

/**
 * Copies encoded media into the JavaScript heap so mediabunny can read it.
 *
 * The js target hands over the backing typed array as-is. wasmJs has to copy, which is the one
 * place a large [dev.jordond.filmstrip.media.MediaSource.Bytes] costs anything. A
 * [dev.jordond.filmstrip.media.MediaSource.Uri] is range-requested instead and never buffered.
 */
internal expect fun ByteArray.toUint8Array(): Uint8Array

/**
 * Copies bytes back out of the JavaScript heap, which is what a read-back frame arrives as.
 *
 * The js target views the same buffer. wasmJs copies, and does it in chunks rather than a byte at a
 * time, because a frame is megabytes and a call per byte would dominate the read.
 */
internal expect fun Uint8Array.toByteArray(): ByteArray

/**
 * True when the page has a `VideoEncoder` global at all. Reading the global directly would throw
 * where it is missing, which is why the check is spelled per target.
 */
internal expect fun hasVideoEncoder(): Boolean

/**
 * True when the page has an `AudioEncoder` global at all.
 */
internal expect fun hasAudioEncoder(): Boolean

/**
 * True when the page has a `VideoDecoder` global at all, which every frame this backend draws is decoded through.
 */
internal expect fun hasVideoDecoder(): Boolean

/**
 * A `VideoDecoder` configured with [config], or null when the browser refuses the config.
 *
 * The caller closes the decoder it gets with [closeVideoDecoder].
 */
internal expect fun openVideoDecoder(config: JsAny): JsAny?

/**
 * Flushes [decoder] with nothing queued, answering true once the flush settles and false when it rejects.
 */
internal expect fun flushVideoDecoder(decoder: JsAny): Promise<JsBoolean>

/**
 * Closes [decoder] unless it is already closed, which rejects a flush still waiting on it.
 */
internal expect fun closeVideoDecoder(decoder: JsAny)

/**
 * Races [promise] against a timer of [ms] milliseconds.
 *
 * The result is the promise's value when it settles first. When the timer wins, [onExpire] runs once and the result is
 * null. The timer is cleared as soon as either side settles.
 */
internal expect fun settleWithin(
  promise: Promise<JsAny?>,
  ms: Double,
  onExpire: () -> Unit,
): Promise<JsAny?>

/**
 * True when the page has an `AudioDecoder` global at all, which every sample the preview plays is decoded through.
 */
internal expect fun hasAudioDecoder(): Boolean

/**
 * True when the page has an `AudioContext` global at all, which the preview's clock and its monitor
 * volume both run on.
 */
internal expect fun hasAudioContext(): Boolean

/**
 * Reads a JavaScript number as a Kotlin [Double]. The js target already represents it as one, so there the call is
 * free. wasmJs converts across the boundary.
 */
internal expect fun JsNumber.asDouble(): Double

/**
 * Reads a JavaScript string as a Kotlin [String]. The js target already represents it as one, so there the call is
 * free. wasmJs copies it across the boundary.
 */
internal expect fun JsString.asString(): String

/**
 * VP9 Profile 2, 10-bit 4:2:0. The one HDR profile any browser encoder here was measured to take.
 */
internal const val HDR_VP9_CODEC: String = "vp09.02.10.10"

/**
 * The encoder codec string WebCodecs accepts, matched to the output size and the grade.
 *
 * H.264 and HEVC carry their level in the codec string, and a level too low for the frame is
 * refused with a message about coded area rather than about the encoder, so the string is picked
 * per size rather than probed once. A profile is 8-bit or 10-bit in the same way, which is why an
 * HDR export has to say so here rather than tagging an 8-bit stream on the way out.
 *
 * @param hdr Whether the encoder is being handed a grade to keep.
 */
internal fun webCodecString(
  codec: VideoCodec,
  size: Size,
  hdr: Boolean = false,
): String =
  when (codec.arm()) {
    VideoCodecArm.H264, VideoCodecArm.Hevc -> {
      // Neither has a browser encoder for its 10-bit profile, so the HDR ladder never picks one and
      // an 8-bit string here can never end up carrying a grade.
      check(!hdr) { "$codec has no browser encoder for a 10-bit profile" }
      if (codec == VideoCodec.H264) {
        when {
          size.height > HEIGHT_1080 -> "avc1.420033"
          size.height > HEIGHT_720 -> "avc1.420028"
          else -> "avc1.42001F"
        }
      } else {
        when {
          size.height > HEIGHT_1080 -> "hvc1.1.6.L153.B0"
          size.height > HEIGHT_720 -> "hvc1.1.6.L120.B0"
          else -> "hvc1.1.6.L93.B0"
        }
      }
    }
    VideoCodecArm.Vp9 -> {
      if (hdr) HDR_VP9_CODEC else "vp09.00.10.08"
    }
    VideoCodecArm.Auto, VideoCodecArm.MatchSource -> {
      error("$codec is resolved by the planner before this is called")
    }
    VideoCodecArm.Vp8, VideoCodecArm.Av1 -> {
      error("$codec is never the ladder's encode pick, only ever copied across")
    }
  }

/**
 * The codec key mediabunny's encoder takes for [webCodecString]'s codec.
 */
internal fun muxCodecKey(codec: VideoCodec): String =
  when (codec.arm()) {
    VideoCodecArm.H264 -> "avc"
    VideoCodecArm.Hevc -> "hevc"
    VideoCodecArm.Vp9 -> "vp9"
    VideoCodecArm.Auto, VideoCodecArm.MatchSource -> error("$codec is resolved by the planner before this is called")
    VideoCodecArm.Vp8, VideoCodecArm.Av1 -> error("$codec is never the ladder's encode pick, only ever copied across")
  }

/**
 * The codec key mediabunny's audio encoder takes for [codec].
 */
internal fun muxAudioCodecKey(codec: AudioCodec): String =
  when (codec.arm()) {
    AudioCodecArm.Aac -> "aac"
    AudioCodecArm.Opus -> "opus"
    AudioCodecArm.Auto,
    AudioCodecArm.Alac,
    AudioCodecArm.Mp3,
    AudioCodecArm.Flac,
    AudioCodecArm.Vorbis,
    AudioCodecArm.None,
    -> error("$codec has no browser audio encoder")
  }

/**
 * The container an encode writes: VP8, VP9 and AV1 go in WebM, the others in MP4.
 *
 * An HDR VP9 encode is the exception and goes in MP4. Both containers carry a complete color tag,
 * but mediabunny rewrites the VP9 frame header's color space bits on every WebM key frame from a
 * map that has no entry for `bt2020-ncl` and writes zero there, while the MP4 muxer leaves the
 * encoder's own header alone.
 *
 * A file with no video track follows its audio instead, so Opus goes in WebM and anything else in MP4.
 *
 * @param video The codec the video track is written with, or null when the file has none.
 * @param audio The codec the audio track is written with.
 * @param hdr Whether the encode carries a grade.
 */
internal fun containerFor(
  video: VideoCodec?,
  audio: AudioCodec = AudioCodec.None,
  hdr: Boolean = false,
): String =
  when {
    video == null -> if (audio == AudioCodec.Opus) WEBM else MP4
    video == VideoCodec.Vp9 && hdr -> MP4
    video == VideoCodec.Vp8 || video == VideoCodec.Vp9 || video == VideoCodec.Av1 -> WEBM
    else -> MP4
  }

/**
 * Whether the file [containerFor] picks for this encode carries [audio].
 *
 * mediabunny's WebM muxer takes no AAC and throws on it, so WebM carries Opus only of the codecs this backend encodes.
 * MP4 carries both AAC and Opus.
 *
 * @param video The codec the video track is written with, or null when the file has none.
 * @param audio The codec the audio track would be written with.
 * @param hdr Whether the encode carries a grade.
 */
internal fun containerCarries(
  video: VideoCodec?,
  audio: AudioCodec,
  hdr: Boolean,
): Boolean = containerFor(video, audio, hdr) != WEBM || audio == AudioCodec.Opus || audio == AudioCodec.None

/**
 * The extension a file written in [container] is named with.
 *
 * An MP4 with no video track is named `.m4a`, the extension a player expects such a file to carry.
 */
internal fun fileExtensionOf(
  container: String,
  writesVideo: Boolean,
): String = if (!writesVideo && container == MP4) "m4a" else container

internal const val MP4: String = "mp4"
internal const val WEBM: String = "webm"

private const val HEIGHT_720 = 720
private const val HEIGHT_1080 = 1080
