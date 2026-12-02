package dev.jordond.filmstrip.media3.internal.bounds

import android.content.Context
import android.media.MediaFormat
import android.os.Looper
import android.util.Pair
import androidx.media3.common.C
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
import androidx.media3.transformer.ImageAssetLoader

internal data class ChosenTracks(
  val audioOrdinal: Int?,
)

internal val MediaItem.chosenTracks: ChosenTracks? get() = localConfiguration?.tag as? ChosenTracks

internal class ChosenTrackAssetLoaderFactory(
  context: Context,
) : AssetLoader.Factory {
  private val context = context.applicationContext
  private val decoders = DefaultDecoderFactory.Builder(this.context).build()
  private val fallback = DefaultAssetLoaderFactory(this.context, decoders, Clock.DEFAULT, null)
  private val graded by lazy { ImageAssetLoader.Factory(this.context, gainmappedPictures(this.context)) }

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
    val chosen =
      editedMediaItem.mediaItem.chosenTracks
        ?: return fallback.createAssetLoader(editedMediaItem, looper, listener, compositionSettings)
    return ExoPlayerAssetLoader
      .Factory(context, decoders, Clock.DEFAULT, null, { ChosenTrackSelector(it, chosen) }, null, null)
      .createAssetLoader(editedMediaItem, looper, listener, compositionSettings)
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
