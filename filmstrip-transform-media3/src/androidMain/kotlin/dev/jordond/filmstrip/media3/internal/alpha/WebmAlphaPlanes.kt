package dev.jordond.filmstrip.media3.internal.alpha

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.internal.webmAlphaDecoderOf
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@UnstableApi
internal class WebmAlphaPlanes(
  dataSources: DataSource.Factory,
  uri: Uri,
  private val codec: CodecKind,
  private val description: String,
) : AlphaPlaneSource {
  private val demux = WebmAlphaDemux(dataSources, uri, codec, description)
  private val join = AlphaPlaneJoin(demux, ::decode, { decoder?.flush() }, ::opaque)
  private var decoder: MediaCodec? = null
  private var width = 0
  private var height = 0
  private var opaqueCodes = ByteArray(0)

  override fun planeAt(sourceTimeUs: Long): AlphaPlane = join.planeAt(sourceTimeUs)

  override fun close() {
    decoder?.let {
      runCatching { it.stop() }
      it.release()
    }
    decoder = null
    demux.close()
  }

  private fun opaque(timeUs: Long): AlphaPlane {
    if (opaqueCodes.isEmpty()) {
      takeFrameSize()
      opaqueCodes = ByteArray(width * height) { OPAQUE_CODE }
    }
    return AlphaPlane(width, height, timeUs, opaqueCodes)
  }

  private fun decode(payload: AlphaPayload): AlphaPlane {
    val bytes = checkNotNull(payload.bytes)
    val codecInstance = decoder ?: openDecoder()
    val deadline = SystemClock.elapsedRealtime() + ALPHA_PLANE_DEADLINE.inWholeMilliseconds
    val inputIndex = awaitInput(codecInstance, deadline)
    val buffer = checkNotNull(codecInstance.getInputBuffer(inputIndex))
    if (bytes.size > buffer.capacity()) fail("has an alpha frame of ${bytes.size} bytes past its decoder's input")
    buffer.clear()
    buffer.put(bytes)
    codecInstance.queueInputBuffer(inputIndex, 0, bytes.size, payload.timeUs, 0)
    return awaitOutput(codecInstance, payload.timeUs, deadline)
  }

  private fun awaitInput(
    instance: MediaCodec,
    deadline: Long,
  ): Int {
    while (SystemClock.elapsedRealtime() < deadline) {
      val index = instance.dequeueInputBuffer(POLL_US)
      if (index >= 0) return index
    }
    fail("did not accept an alpha frame within $ALPHA_PLANE_DEADLINE")
  }

  private fun awaitOutput(
    instance: MediaCodec,
    timeUs: Long,
    deadline: Long,
  ): AlphaPlane {
    val info = MediaCodec.BufferInfo()
    while (SystemClock.elapsedRealtime() < deadline) {
      val index = instance.dequeueOutputBuffer(info, POLL_US)
      if (index < 0) continue
      val plane = instance.readPlane(index, info.presentationTimeUs)
      instance.releaseOutputBuffer(index, false)
      if (plane != null && info.presentationTimeUs == timeUs) return plane
    }
    fail("did not decode an alpha frame within $ALPHA_PLANE_DEADLINE")
  }

  private fun MediaCodec.readPlane(
    index: Int,
    timeUs: Long,
  ): AlphaPlane? {
    val image = getOutputImage(index) ?: return null
    try {
      val luma = image.planes[0]
      val crop = image.cropRect
      val planeWidth = crop.width()
      val planeHeight = crop.height()
      val codes = ByteArray(planeWidth * planeHeight)
      val buffer = luma.buffer
      for (row in 0 until planeHeight) {
        val from = (crop.top + row) * luma.rowStride + crop.left * luma.pixelStride
        for (column in 0 until planeWidth) {
          codes[row * planeWidth + column] =
            buffer.get(from + column * luma.pixelStride)
        }
      }
      return AlphaPlane(planeWidth, planeHeight, timeUs, codes)
    } finally {
      image.close()
    }
  }

  private val mime: String get() = if (codec == CodecKind.Vp9) VP9_MIME else VP8_MIME

  private fun takeFrameSize(): String {
    val format = demux.videoFormat ?: fail("has no video format")
    val name = webmAlphaDecoderOf(codec) ?: fail("has no software decoder for its alpha")
    if (!decoderTakes(name, format.width, format.height)) {
      fail("has a ${format.width}x${format.height} frame its alpha decoder $name does not take")
    }
    width = format.width
    height = format.height
    return name
  }

  private fun decoderTakes(
    name: String,
    frameWidth: Int,
    frameHeight: Int,
  ): Boolean =
    MediaCodecList(MediaCodecList.REGULAR_CODECS)
      .codecInfos
      .firstOrNull { it.name == name }
      ?.getCapabilitiesForType(mime)
      ?.videoCapabilities
      ?.isSizeSupported(frameWidth, frameHeight) == true

  private fun openDecoder(): MediaCodec {
    demux.peek()
    val name = takeFrameSize()
    val media =
      MediaFormat.createVideoFormat(mime, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, alphaPayloadLimit(width, height).toInt())
      }
    val instance =
      try {
        MediaCodec.createByCodecName(name)
      } catch (unavailable: IOException) {
        fail("could not open its alpha decoder: ${unavailable.message}")
      }
    decoder = instance
    try {
      instance.configure(media, null, null, 0)
      instance.start()
    } catch (refused: RuntimeException) {
      close()
      fail("could not start its alpha decoder: ${refused.message}")
    }
    return instance
  }

  private fun fail(reason: String): Nothing =
    throw Media3LoweringFailure(FilmstripError.SourceUnreadable(description, "$description $reason"))
}

internal val ALPHA_PLANE_DEADLINE: Duration = 5.seconds

private const val POLL_US = 10_000L
private const val OPAQUE_CODE: Byte = -1
private const val VP9_MIME = "video/x-vnd.on2.vp9"
private const val VP8_MIME = "video/x-vnd.on2.vp8"
