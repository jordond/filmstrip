package dev.jordond.filmstrip.media3.internal.bounds

import android.content.Context
import android.media.MediaFormat
import android.os.Looper
import android.util.Pair
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.MappingTrackSelector.MappedTrackInfo
import androidx.media3.transformer.AssetLoader
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ImageAssetLoader
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.encoder.carriesVpcC
import dev.jordond.filmstrip.media3.internal.encoder.vp9CodecPrivateOf
import dev.jordond.filmstrip.media3.internal.encoder.vp9MatroskaPrivateOf
import dev.jordond.filmstrip.media3.internal.preview.copyFactory
import dev.jordond.filmstrip.media3.internal.preview.exportFactory
import dev.jordond.filmstrip.media3.internal.still.StillBitmapLoader
import dev.jordond.filmstrip.media3.internal.still.StillLimits

internal data class ChosenTracks(
  val audioOrdinal: Int?,
  val track: Int,
  val lone: LoneTrack?,
)

internal val MediaItem.isStill: Boolean
  get() =
    localConfiguration?.let { it.imageDurationMs != C.TIME_UNSET || it.mimeType?.let(MimeTypes::isImage) == true } ==
      true

internal val MediaItem.chosenTracks: ChosenTracks? get() = localConfiguration?.tag as? ChosenTracks

internal class ChosenTrackAssetLoaderFactory(
  context: Context,
  private val copy: CopyTarget? = null,
  private val limits: StillLimits = StillLimits(),
) : AssetLoader.Factory {
  private val context = context.applicationContext
  private val decoders = DefaultDecoderFactory.Builder(this.context).setEnableDecoderFallback(true).build()
  private val fallback = DefaultAssetLoaderFactory(this.context, decoders, Clock.DEFAULT, null)
  private val pictures by lazy {
    ImageAssetLoader.Factory(this.context, PremultipliedLoader(StillBitmapLoader(this.context, limits)))
  }
  private val graded by lazy { ImageAssetLoader.Factory(this.context, gainmappedPictures(this.context, limits)) }

  override fun createAssetLoader(
    editedMediaItem: EditedMediaItem,
    looper: Looper,
    listener: AssetLoader.Listener,
    compositionSettings: AssetLoader.CompositionSettings,
  ): AssetLoader {
    editedMediaItem.mediaItem.pictureGrade?.let {
      return graded.createAssetLoader(
        editedMediaItem,
        looper,
        RecoloredListener(listener, it.colorInfo),
        compositionSettings,
      )
    }
    val formatted = copy?.let { Media3CopyFormatListener(listener, it.hidden, it.container, it.frameRate) } ?: listener
    if (editedMediaItem.mediaItem.isStill) {
      return pictures.createAssetLoader(editedMediaItem, looper, formatted, compositionSettings)
    }
    val chosen =
      editedMediaItem.mediaItem.chosenTracks
        ?: return fallback.createAssetLoader(editedMediaItem, looper, formatted, compositionSettings)
    val sources = if (copy == null) exportFactory(context, chosen.lone) else copyFactory(context, chosen.lone)
    return ExoPlayerAssetLoader
      .Factory(context, decoders, Clock.DEFAULT, sources, { ChosenTrackSelector(it, chosen) }, null, null)
      .createAssetLoader(editedMediaItem, looper, formatted, compositionSettings)
  }
}

internal class HiddenPixelAspect {
  @Volatile
  var format: Format? = null
}

internal class CopyTarget(
  val hidden: HiddenPixelAspect,
  val container: Container,
  val frameRate: FrameRate?,
)

internal class Media3CopyFormatListener(
  private val listener: AssetLoader.Listener,
  private val hidden: HiddenPixelAspect,
  private val container: Container,
  private val frameRate: FrameRate?,
) : AssetLoader.Listener by listener {
  override fun onTrackAdded(
    inputFormat: Format,
    supportedOutputTypes: Int,
  ): Boolean {
    if (!MimeTypes.isVideo(inputFormat.sampleMimeType)) return listener.onTrackAdded(inputFormat, supportedOutputTypes)
    val builder = inputFormat.buildUpon()
    if (inputFormat.pixelWidthHeightRatio != SQUARE) {
      hidden.format = inputFormat
      builder.setPixelWidthHeightRatio(SQUARE)
    }
    if (inputFormat.sampleMimeType == MimeTypes.VIDEO_VP9) {
      val config = vp9ConfigFor(inputFormat)
      if (config == null) {
        listener.onError(unreadableConfig(container))
        return false
      }
      config.takeIf { it.isNotEmpty() }?.let { builder.setInitializationData(listOf(it)) }
    }
    return listener.onTrackAdded(builder.build(), supportedOutputTypes)
  }

  private fun vp9ConfigFor(format: Format): ByteArray? {
    val rate = frameRate?.toDouble()?.toFloat()
    val held = format.initializationData.firstOrNull()
    return when (container) {
      Container.WebM -> {
        if (held != null && format.carriesVpcC()) vp9MatroskaPrivateOf(format, rate) else held ?: ByteArray(0)
      }
      else -> {
        if (format.carriesVpcC()) held else vp9CodecPrivateOf(format, rate)
      }
    }
  }

  private fun unreadableConfig(container: Container): ExportException =
    ExportException.createForAssetLoader(
      IllegalArgumentException(
        "the source's VP9 codec config is unreadable, so a copy into a $container file is refused",
      ),
      ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    )

  private companion object {
    const val SQUARE = 1f
  }
}

private class ChosenTrackSelector(
  context: Context,
  private val chosen: ChosenTracks,
) : DefaultTrackSelector(context, EXPORT_PARAMETERS) {
  override fun selectVideoTrack(
    mappedTrackInfo: MappedTrackInfo,
    rendererFormatSupports: Array<Array<IntArray>>,
    mixedMimeTypeSupports: IntArray,
    params: Parameters,
    selectedAudioLanguage: String?,
  ): Pair<ExoTrackSelection.Definition, Int>? = mappedTrackInfo.selectionOf(C.TRACK_TYPE_VIDEO, 0)

  override fun selectAudioTrack(
    mappedTrackInfo: MappedTrackInfo,
    rendererFormatSupports: Array<Array<IntArray>>,
    rendererMixedMimeTypeAdaptationSupports: IntArray,
    params: Parameters,
  ): Pair<ExoTrackSelection.Definition, Int>? =
    chosen.audioOrdinal?.let { mappedTrackInfo.selectionOf(C.TRACK_TYPE_AUDIO, it) }
}

private fun MappedTrackInfo.selectionOf(
  trackType: Int,
  ordinal: Int,
): Pair<ExoTrackSelection.Definition, Int>? {
  val groups = mutableListOf<kotlin.Pair<TrackGroup, Int>>()
  for (renderer in 0 until rendererCount) {
    if (getRendererType(renderer) != trackType) continue
    val mapped = getTrackGroups(renderer)
    for (group in 0 until mapped.length) groups += mapped[group] to renderer
  }
  val (group, renderer) = groups.getOrNull(ordinal) ?: return null
  return Pair(ExoTrackSelection.Definition(group, 0), renderer)
}

private val EXPORT_PARAMETERS =
  DefaultTrackSelector.Parameters
    .Builder()
    .setForceHighestSupportedBitrate(true)
    .setConstrainAudioChannelCountToDeviceCapabilities(false)
    .build()

internal fun trackIndexOf(
  formats: List<MediaFormat>,
  trackType: Int,
  ordinal: Int,
): Int? = trackIndicesOf(formats, trackType).getOrNull(ordinal)

internal fun trackIndicesOf(
  formats: List<MediaFormat>,
  trackType: Int,
): List<Int> =
  formats.indices.filter {
    MimeTypes.getTrackType(formats[it].getString(MediaFormat.KEY_MIME)) == trackType
  }
