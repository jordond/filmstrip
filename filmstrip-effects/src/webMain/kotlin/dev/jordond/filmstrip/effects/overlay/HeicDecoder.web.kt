@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.media.blobOf
import dev.jordond.filmstrip.media.toByteArray
import dev.jordond.filmstrip.picture.heif.HeifCodedImage
import dev.jordond.filmstrip.picture.heif.hevcCodecString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsBoolean
import kotlin.js.Promise
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal var hevcConfigSupported: suspend (codec: String, description: JsAny) -> Boolean = { codec, description ->
  runCatching {
    val config = JSON.parse<DecoderConfig>("{}")
    config.codec = codec
    config.description = description
    VideoDecoderStatics
      .isConfigSupported(config)
      .await()
      .supported
      ?.toBoolean() == true
  }.getOrDefault(false)
}

internal var newHevcDecoder: (VideoDecoderInit) -> HevcDecoder = { init -> BrowserHevcDecoder(init) }

internal suspend fun decodeRun(
  run: List<HeifCodedImage>,
  onFrame: suspend (HeifCodedImage, DecodedFrame) -> Boolean,
): OverlayDecode? {
  val configuration = run.first().configuration
  val codec = hevcCodecString(configuration) ?: return OverlayDecode.Undecodable
  val description = blobOf(configuration, OCTET_STREAM).arrayBuffer().await()
  if (!hevcConfigSupported(codec, description)) return OverlayDecode.Refused(BROWSER_HEVC_DECODER_MISSING)
  val config = JSON.parse<DecoderConfig>("{}")
  config.codec = codec
  config.description = description
  var failed = false
  var declined = false
  var output = false
  var unread = false
  var refused: String? = null
  val pending = Job()
  val scope = CoroutineScope(pending + Dispatchers.Unconfined)
  val init = JSON.parse<VideoDecoderInit>("{}")
  init.output = { frame ->
    output = true
    scope.launch {
      try {
        if (refused != null || failed || unread) return@launch
        if (!onFrame(run[frame.timestamp.toInt()], frame)) unread = true
      } catch (stop: FrameRefused) {
        refused = refused ?: stop.reason
      } catch (_: Throwable) {
        failed = true
      } finally {
        frame.close()
      }
    }
  }
  init.error = {
    if (!output) declined = true
    failed = true
  }
  val decoder = newHevcDecoder(init)
  try {
    decoder.configure(config)
    run.forEachIndexed { index, image ->
      val chunk = JSON.parse<ChunkInit>("{}")
      chunk.type = "key"
      chunk.timestamp = index.toDouble()
      chunk.data = blobOf(image.sample, OCTET_STREAM).arrayBuffer().await()
      decoder.decode(EncodedChunk(chunk))
    }
    val finished =
      withinPatience(hevcDecodeTimeout) {
        decoder.flush().await()
        pending.complete()
        pending.join()
        true
      }
    if (finished != true) return OverlayDecode.Refused(hevcTimedOut(hevcDecodeTimeout))
  } catch (_: Throwable) {
    failed = true
  } finally {
    pending.cancel()
    runCatching { decoder.close() }
  }
  return when {
    refused != null -> OverlayDecode.Refused(refused!!)
    unread -> OverlayDecode.Refused(BROWSER_HEVC_FRAME_UNREAD)
    declined -> OverlayDecode.Refused(BROWSER_HEVC_DECODER_MISSING)
    failed -> OverlayDecode.Undecodable
    else -> null
  }
}

internal suspend fun convertedRgba(frame: DecodedFrame): ByteArray? {
  val options = JSON.parse<JsAny>(RGBA_OPTIONS)
  val destination = ReadBytes(frame.allocationSize(options))
  frame.copyTo(destination, options).await()
  return destination.buffer.toByteArray()
}

internal val BROWSER_HEVC_DECODER_MISSING: String =
  "This browser cannot decode the HEVC a HEIC is stored in, so nothing could be drawn from the picture. Use a " +
    "browser " +
    "with an HEVC decoder, or pass the picture as a PNG or JPEG."

internal val BROWSER_HEVC_FRAME_UNREAD: String =
  "This browser decoded the HEVC of a HEIC into a frame layout filmstrip does not read, so nothing could be drawn " +
    "from the picture."

internal val BROWSER_HEIC_ALPHA_FILL_UNREAD: String =
  "The HEIC's alpha is put together over a canvas colour, which filmstrip does not read in the browser, so this " +
    "overlay picture cannot be drawn."

internal val BROWSER_HEVC_OPAQUE_DEEP_FRAME: List<Degradation> =
  listOf(
    Degradation(
      DegradationReason.PrecisionReduced,
      "This browser hands a HEIC deeper than eight bits out only as eight-bit RGB, so the picture loses the steps " +
        "between eight-bit codes.",
    ),
    Degradation(
      DegradationReason.ColorSpaceConverted,
      "This browser converts a HEIC deeper than eight bits to RGB with its own matrix, so its colours can differ " +
        "slightly from the ones the file describes.",
    ),
  )

internal val BROWSER_HEVC_CONVERTED: List<Degradation> =
  listOf(
    Degradation(
      DegradationReason.ColorSpaceConverted,
      "The file does not say how this HEIC's samples turn into colour, so the browser converts them with its own " +
        "matrix.",
    ),
  )

internal var hevcDecodeTimeout: Duration = 30.seconds

private fun hevcTimedOut(patience: Duration): String =
  "This browser did not finish decoding the HEVC of a HEIC within $patience, so nothing could be drawn from the " +
    "picture."

internal external interface HevcDecoder : JsAny {
  fun configure(config: DecoderConfig)

  fun decode(chunk: EncodedChunk)

  fun flush(): Promise<JsAny?>

  fun close()
}

@JsName("VideoDecoder")
internal external class BrowserHevcDecoder(
  init: VideoDecoderInit,
) : HevcDecoder {
  override fun configure(config: DecoderConfig)

  override fun decode(chunk: EncodedChunk)

  override fun flush(): Promise<JsAny?>

  override fun close()
}

@JsName("VideoDecoder")
internal external object VideoDecoderStatics : JsAny {
  fun isConfigSupported(config: DecoderConfig): Promise<ConfigSupport>
}

internal external interface VideoDecoderInit : JsAny {
  var output: (DecodedFrame) -> Unit

  var error: (JsAny) -> Unit
}

internal external interface DecoderConfig : JsAny {
  var codec: String

  var description: JsAny
}

internal external interface ConfigSupport : JsAny {
  val supported: JsBoolean?
}

internal external interface ChunkInit : JsAny {
  var type: String

  var timestamp: Double

  var data: JsAny
}

@JsName("EncodedVideoChunk")
internal external class EncodedChunk(
  init: ChunkInit,
) : JsAny

private const val RGBA_OPTIONS = """{"format":"RGBA"}"""
private const val OCTET_STREAM = "application/octet-stream"
