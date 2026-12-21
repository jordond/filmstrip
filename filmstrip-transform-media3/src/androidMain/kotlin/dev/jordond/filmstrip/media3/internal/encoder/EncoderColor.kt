package dev.jordond.filmstrip.media3.internal.encoder

import android.content.Context
import android.media.MediaCodecInfo
import android.media.metrics.LogSessionId
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Codec
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EncoderSelector
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate

internal class EncoderColor(
  private val delegate: Codec.EncoderFactory,
  private val pinned: (encoder: String) -> Codec.EncoderFactory,
  private val probe: EncoderColorProbe,
  private val log: (String) -> Unit = { Log.w(TAG, it) },
  private val sdkInt: Int = Build.VERSION.SDK_INT,
  private val frameRate: FrameRate? = null,
  private val writesVpcC: Boolean = true,
) : Codec.EncoderFactory {
  /**
   * The encoder whose output was tagged with another color than media3 asked for, or null while none was.
   *
   * Written when media3 creates the encoder, read after the export finishes.
   */
  @Volatile
  var retag: Retag? = null
    private set

  /**
   * The name of the video encoder media3 was handed last, or null while it was handed none.
   *
   * Written when media3 creates the encoder, read after the export finishes.
   */
  @Volatile
  var videoEncoder: String? = null
    private set

  override fun createForAudioEncoding(
    format: Format,
    logSessionId: LogSessionId?,
  ): Codec = aacTailPadded(aacPrimed(delegate.createForAudioEncoding(format, logSessionId)), sdkInt)

  override fun createForVideoEncoding(
    format: Format,
    logSessionId: LogSessionId?,
  ): Codec =
    vp9Described(videoEncoderFor(format, logSessionId), pacedFormat(format), writesVpcC).also {
      videoEncoder =
        it.name
    }

  private fun pacedFormat(format: Format): Format =
    if (frameRate == null) format else format.buildUpon().setFrameRate(frameRate.toDouble().toFloat()).build()

  private fun videoEncoderFor(
    format: Format,
    logSessionId: LogSessionId?,
  ): Codec {
    val paced = pacedFormat(format)
    val made =
      if (paced.colorInfo?.isSdrBt601() == true) {
        paced.buildUpon().setColorInfo(ColorInfo.SDR_BT709_LIMITED).build()
      } else {
        paced
      }
    val encoder = delegate.createForVideoEncoding(made, logSessionId)
    val requested = made.colorInfo?.takeIf { it.isSdrBt709Limited() } ?: return encoder
    val mimeType = made.sampleMimeType ?: return encoder
    val name = encoder.name
    val configured = encoder.configurationFormat
    val request = EncoderColorRequest(name, mimeType, SizeTier.of(configured.width, configured.height), requested)
    val written =
      when (val answer = written(request)) {
        is WrittenColor.Unclear -> {
          log("$name keeps ${requested.described()}, its color is unclear: ${answer.reason}")
          return encoder
        }
        is WrittenColor.Measured -> {
          answer.color
        }
      }
    if (written == requested) return encoder
    encoder.release()
    val retaggedFormat = made.buildUpon().setColorInfo(written).build()
    val retagged = pinned(name).createForVideoEncoding(retaggedFormat, logSessionId)
    val retaggedName = retagged.name
    if (retaggedName != name) {
      retagged.release()
      throw ExportException.createForCodec(
        IllegalStateException("the factory pinned to $name made $retaggedName, which was not measured"),
        ExportException.ERROR_CODE_ENCODER_INIT_FAILED,
        ExportException.CodecInfo(retaggedFormat.toString(), true, false, retaggedName),
      )
    }
    retag = Retag(name, requested, written)
    return retagged
  }

  private fun written(request: EncoderColorRequest): WrittenColor =
    try {
      probe.written(request)
    } catch (thrown: Exception) {
      if (thrown is InterruptedException) Thread.currentThread().interrupt()
      WrittenColor.Unclear("the probe threw $thrown")
    }

  @OptIn(markerClass = [ExperimentalApi::class])
  override fun isVideoFormatSupported(format: Format): Boolean = delegate.isVideoFormatSupported(format)

  override fun audioNeedsEncoding(): Boolean = delegate.audioNeedsEncoding()

  override fun videoNeedsEncoding(): Boolean = delegate.videoNeedsEncoding()
}

internal fun encoderFactory(
  context: Context,
  bitrate: Bitrate?,
  keyFrameSeconds: Float?,
  audioBitrate: Bitrate?,
  constantBitrate: Boolean = false,
): Codec.EncoderFactory =
  encoderFactoryBuilder(context, bitrate, keyFrameSeconds, audioBitrate, constantBitrate).build()

internal fun pinnedEncoderFactory(
  context: Context,
  encoder: String,
  bitrate: Bitrate?,
  keyFrameSeconds: Float?,
  audioBitrate: Bitrate?,
  constantBitrate: Boolean = false,
): Codec.EncoderFactory =
  encoderFactoryBuilder(context, bitrate, keyFrameSeconds, audioBitrate, constantBitrate)
    .setVideoEncoderSelector { mimeType ->
      ImmutableList.copyOf(EncoderSelector.DEFAULT.selectEncoderInfos(mimeType).filter { it.name == encoder })
    }.build()

internal fun videoEncoderSettings(
  bitrate: Bitrate?,
  keyFrameSeconds: Float?,
  constantBitrate: Boolean = false,
): VideoEncoderSettings {
  if (bitrate == null && keyFrameSeconds == null && !constantBitrate) return VideoEncoderSettings.DEFAULT
  val settings = VideoEncoderSettings.Builder()
  if (constantBitrate) settings.setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
  bitrate?.let { settings.setBitrate(it.bitsPerSecond.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
  keyFrameSeconds?.let { settings.setiFrameIntervalSeconds(it) }
  return settings.build()
}

internal fun usesConstantBitrate(codec: VideoCodec): Boolean = codec == VideoCodec.Vp9

internal fun keyFrameSecondsOf(output: OutputFormat): Float? =
  output.keyFrameSpacing?.let { (it / output.frameRate.toDouble()).toFloat() }

internal fun audioEncoderSettings(bitrate: Bitrate?): AudioEncoderSettings =
  bitrate?.let { AudioEncoderSettings.Builder().setBitrate(it.bitsPerSecond.toInt()).build() }
    ?: AudioEncoderSettings.DEFAULT

private fun encoderFactoryBuilder(
  context: Context,
  bitrate: Bitrate?,
  keyFrameSeconds: Float?,
  audioBitrate: Bitrate?,
  constantBitrate: Boolean,
): DefaultEncoderFactory.Builder =
  DefaultEncoderFactory
    .Builder(context)
    .setRequestedVideoEncoderSettings(videoEncoderSettings(bitrate, keyFrameSeconds, constantBitrate))
    .setRequestedAudioEncoderSettings(audioEncoderSettings(audioBitrate))

internal class Retag(
  val encoder: String,
  val requested: ColorInfo,
  val written: ColorInfo,
)

internal fun retagReport(
  path: ExportPath,
  retag: Retag?,
): Adjustment? {
  if (path == ExportPath.Copy || retag == null) return null
  val primaries =
    if (retag.written.colorSpace == C.COLOR_SPACE_BT601) {
      " Android names the primaries and the matrix together, so the file records BT.470 BG primaries as well, and a " +
        "color-managed player can show greens a shade apart from the preview."
    } else {
      ""
    }
  return Adjustment(
    kind = AdjustmentKind.ColorSpaceChanged,
    requested = retag.requested.described(),
    resolved = retag.written.described(),
    message =
      "This export ran on ${retag.encoder}, which was measured writing ${retag.written.described()} when asked for " +
        "${retag.requested.described()}. The file is tagged with what it writes, so its colors decode as " +
        "authored.$primaries",
  )
}

private fun ColorInfo.described(): String {
  val space = if (colorSpace == C.COLOR_SPACE_BT601) ColorSpace.Bt601 else ColorSpace.Bt709
  val range = if (colorRange == C.COLOR_RANGE_FULL) "full" else "limited"
  return "$space at $range range"
}

private fun ColorInfo.isSdrBt709Limited(): Boolean =
  colorSpace == C.COLOR_SPACE_BT709 && colorRange == C.COLOR_RANGE_LIMITED && colorTransfer == C.COLOR_TRANSFER_SDR

private fun ColorInfo.isSdrBt601(): Boolean = colorSpace == C.COLOR_SPACE_BT601 && colorTransfer == C.COLOR_TRANSFER_SDR

private const val TAG = "filmstrip-media3"
