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
import dev.jordond.filmstrip.internal.alphaDecoderOf
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@UnstableApi
internal class AlphaPlanes(
  dataSources: DataSource.Factory,
  uri: Uri,
  private val samples: AlphaSamples,
  private val description: String,
) : AlphaPlaneSource {
  private val demux = AlphaDemux(dataSources, uri, samples, description)
  private val decoding = Decoding()
  private val join = AlphaPlaneJoin(demux, decoding, samples.reorder, ::opaque)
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

  private inner class Decoding : AlphaDecoder {
    private var deadline = 0L

    override var drained = false
      private set

    override fun arm() {
      deadline = SystemClock.elapsedRealtime() + ALPHA_PLANE_DEADLINE.inWholeMilliseconds
    }

    override fun offer(payload: AlphaPayload): Boolean {
      val bytes = checkNotNull(payload.bytes)
      val instance = decoder ?: openDecoder()
      val index = inputOf(instance) ?: return false
      val buffer = checkNotNull(instance.getInputBuffer(index))
      if (bytes.size > buffer.capacity()) fail("has an alpha frame of ${bytes.size} bytes past its decoder's input")
      buffer.clear()
      buffer.put(bytes)
      instance.queueInputBuffer(index, 0, bytes.size, payload.timeUs, 0)
      return true
    }

    override fun end(): Boolean {
      val instance = checkNotNull(decoder)
      val index = inputOf(instance) ?: return false
      instance.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
      return true
    }

    override fun take(): AlphaPlane? {
      val instance = checkNotNull(decoder)
      val info = MediaCodec.BufferInfo()
      val index = instance.dequeueOutputBuffer(info, POLL_US)
      if (index < 0) {
        if (isLate()) fail("did not decode an alpha frame within $ALPHA_PLANE_DEADLINE")
        return null
      }
      if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) drained = true
      val plane = if (info.size > 0) instance.readPlane(index, info.presentationTimeUs) else null
      instance.releaseOutputBuffer(index, false)
      if (plane != null) arm()
      return plane
    }

    override fun flush() {
      decoder?.flush()
      drained = false
    }

    private fun inputOf(instance: MediaCodec): Int? {
      val index = instance.dequeueInputBuffer(POLL_US)
      if (index >= 0) return index
      if (isLate()) fail("did not accept an alpha frame within $ALPHA_PLANE_DEADLINE")
      return null
    }

    private fun isLate(): Boolean = SystemClock.elapsedRealtime() >= deadline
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

  private val codec: CodecKind get() = samples.codec

  private val mime: String
    get() =
      when (codec) {
        CodecKind.Hevc -> MediaFormat.MIMETYPE_VIDEO_HEVC
        CodecKind.Vp9 -> VP9_MIME
        else -> VP8_MIME
      }

  private fun takeFrameSize(): String {
    val format = demux.videoFormat ?: fail("has no video format")
    val name = alphaDecoderOf(codec) ?: fail("has no software decoder for its alpha")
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
    val format = checkNotNull(demux.videoFormat)
    val sets = samples.setsOf(format)
    if (sets == null && codec == CodecKind.Hevc) fail("has no alpha layer its decoder takes")
    val media =
      MediaFormat.createVideoFormat(mime, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, alphaPayloadLimit(width, height).toInt())
        sets?.let { setByteBuffer("csd-0", ByteBuffer.wrap(it)) }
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
