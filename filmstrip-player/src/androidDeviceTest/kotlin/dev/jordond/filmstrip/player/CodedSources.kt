package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal object CodedSources {
  const val WIDTH = 640
  const val HEIGHT = 360
  const val BITS = 8
  const val BARS = BITS + 2
  const val NO_CODE = -1

  fun source(
    rate: Int,
    frames: Int,
    base: Int = 0,
  ): File {
    val file = File(contractContext().cacheDir, "coded-$rate-$frames-$base.mp4")
    if (file.exists()) return file
    val part = File(file.path + ".part")
    val format =
      MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
        setInteger(MediaFormat.KEY_FRAME_RATE, rate)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
      }
    val name = checkNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format))
    val codec = MediaCodec.createByCodecName(name)
    val muxer = MediaMuxer(part.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    try {
      codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      codec.start()
      encode(codec, muxer, rate, frames, base)
      muxer.stop()
    } finally {
      muxer.release()
      codec.release()
    }
    check(part.renameTo(file))
    return file
  }

  fun sampleTimes(file: File): List<Duration> {
    val extractor = MediaExtractor().apply { setDataSource(file.path) }
    try {
      extractor.selectTrack(0)
      val times = mutableListOf<Duration>()
      while (extractor.sampleTime >= 0) {
        times += extractor.sampleTime.microseconds
        extractor.advance()
      }
      return times.sorted()
    } finally {
      extractor.release()
    }
  }

  suspend fun SurfaceView.shownCode(): Int {
    val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    val status =
      suspendCancellableCoroutine { continuation ->
        PixelCopy.request(this, bitmap, { continuation.resume(it) }, Handler(Looper.getMainLooper()))
      }
    if (status != PixelCopy.SUCCESS) return NO_CODE
    return codeOf(bitmap.width, bitmap.height) { x, y -> bitmap.getPixel(x, y) }.also { bitmap.recycle() }
  }

  fun codeOf(
    width: Int,
    height: Int,
    pixel: (Int, Int) -> Int,
  ): Int {
    val y = height / 4
    val levels = (0 until BARS).map { bar -> lumaOf(pixel(width * (2 * bar + 1) / (BARS * 2), y)) }
    val white = levels.first()
    val black = levels.last()
    if (white - black < MIN_SPREAD) return NO_CODE
    val threshold = (white + black) / 2
    return (1..BITS).fold(0) { code, bar -> code * 2 + if (levels[bar] > threshold) 1 else 0 }
  }

  private fun encode(
    codec: MediaCodec,
    muxer: MediaMuxer,
    rate: Int,
    frames: Int,
    base: Int,
  ) {
    val info = MediaCodec.BufferInfo()
    var fed = 0
    var track = -1
    var done = false
    while (!done) {
      if (fed <= frames) {
        val index = codec.dequeueInputBuffer(WAIT_US)
        if (index >= 0) {
          val pts = fed * MICROS_PER_SECOND / rate
          if (fed == frames) {
            codec.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
          } else {
            drawCode(checkNotNull(codec.getInputImage(index)), base + fed)
            codec.queueInputBuffer(index, 0, WIDTH * HEIGHT * 3 / 2, pts, 0)
          }
          fed++
        }
      }
      val out = codec.dequeueOutputBuffer(info, WAIT_US)
      if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
        track = muxer.addTrack(codec.outputFormat)
        muxer.start()
      } else if (out >= 0) {
        val buffer = checkNotNull(codec.getOutputBuffer(out))
        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
          muxer.writeSampleData(track, buffer, info)
        }
        codec.releaseOutputBuffer(out, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
      }
    }
  }

  private fun drawCode(
    image: Image,
    code: Int,
  ) {
    val luma = image.planes[0]
    val row = ByteArray(WIDTH)
    for (x in 0 until WIDTH) {
      val on =
        when (val bar = x * BARS / WIDTH) {
          0 -> true
          BARS - 1 -> false
          else -> (code shr (BITS - bar)) and 1 == 1
        }
      row[x] = (if (on) LUMA_ON else LUMA_OFF).toByte()
    }
    for (y in 0 until HEIGHT) {
      for (x in 0 until WIDTH) luma.buffer.put(y * luma.rowStride + x * luma.pixelStride, row[x])
    }
    for (plane in listOf(image.planes[1], image.planes[2])) {
      for (y in 0 until HEIGHT / 2) {
        for (x in 0 until WIDTH / 2) plane.buffer.put(y * plane.rowStride + x * plane.pixelStride, CHROMA_GREY)
      }
    }
  }

  private fun lumaOf(color: Int): Int = ((color shr 16 and 0xff) + (color shr 8 and 0xff) + (color and 0xff)) / 3

  private const val MIN_SPREAD = 40
  private const val BIT_RATE = 4_000_000
  private const val WAIT_US = 10_000L
  private const val MICROS_PER_SECOND = 1_000_000L
  private const val LUMA_ON = 235
  private const val LUMA_OFF = 16
  private const val CHROMA_GREY: Byte = -128
}
