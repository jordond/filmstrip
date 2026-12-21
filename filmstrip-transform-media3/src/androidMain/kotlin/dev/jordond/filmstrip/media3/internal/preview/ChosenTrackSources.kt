package dev.jordond.filmstrip.media3.internal.preview

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.CmcdConfiguration
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.util.ReleasableExecutor
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.amr.AmrExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.AdtsExtractor
import com.google.common.base.Supplier
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media3.internal.bounds.BaseLayerExtractors
import dev.jordond.filmstrip.media3.internal.bounds.ChosenTracks
import dev.jordond.filmstrip.media3.internal.bounds.LoneTrack
import dev.jordond.filmstrip.media3.internal.bounds.LoneTrackExtractors
import dev.jordond.filmstrip.media3.internal.bounds.chosenTracks

/**
 * The media source factory a preview's `CompositionPlayer` builds each item's source with, and a frame reader its
 * item's.
 *
 * An item carrying [ChosenTracks] reads its container through extractors that hand the player only the tracks it
 * names, so the player has no other audio track to pick. Every other item goes to a factory built the way the player
 * builds its own. Every setting handed to this factory reaches both, and every factory built for a chosen item after.
 *
 * A player's host builds an instance of its own. A frame reader takes the one [readbackSourceFactory] shares, which
 * narrows a readback or a thumbnail to the first video track, as the player and an export read it.
 */
@InternalFilmstripApi
public class ChosenTrackMediaSourceFactory private constructor(
  private val context: Context,
  private val fallback: DefaultMediaSourceFactory,
  private val reach: KeySeekReach?,
  private val hold: SeekHold?,
) : MediaSource.Factory {
  private val settings = mutableListOf<(MediaSource.Factory) -> Unit>()

  /**
   * Builds the factory against [context]'s application context, which every source it builds reads through.
   *
   * @param context Any context of the app the preview runs in.
   */
  public constructor(
    context: Context,
  ) : this(context.applicationContext, playerFactory(context.applicationContext, null), null, null)

  /**
   * Builds the factory against [context]'s application context, which every source it builds reads through.
   *
   * Every source it builds starts decode where [reach] says while it is armed, and hands its decoders nothing while
   * [hold] is held.
   *
   * @param context Any context of the app the preview runs in.
   * @param reach The reach the sources read, which the preview's seeks arm.
   * @param hold The hold the sources read, which the preview's seeks take.
   */
  public constructor(
    context: Context,
    reach: KeySeekReach,
    hold: SeekHold,
  ) : this(context.applicationContext, playerFactory(context.applicationContext, null), reach, hold)

  override fun createMediaSource(mediaItem: MediaItem): MediaSource {
    val chosen = mediaItem.chosenTracks
    val source =
      if (chosen == null) {
        fallback.createMediaSource(mediaItem)
      } else {
        val factory = playerFactory(context, chosen)
        settings.forEach { it(factory) }
        factory.createMediaSource(mediaItem)
      }
    return if (reach != null && hold != null) KeySeekMediaSource(source, reach, hold, chosen?.track) else source
  }

  override fun getSupportedTypes(): IntArray = fallback.supportedTypes

  override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory =
    setting { it.setDrmSessionManagerProvider(provider) }

  override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory =
    setting { it.setLoadErrorHandlingPolicy(policy) }

  override fun setCmcdConfigurationFactory(factory: CmcdConfiguration.Factory): MediaSource.Factory =
    setting { it.setCmcdConfigurationFactory(factory) }

  override fun setSubtitleParserFactory(factory: SubtitleParser.Factory): MediaSource.Factory =
    setting { it.setSubtitleParserFactory(factory) }

  @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
  override fun experimentalParseSubtitlesDuringExtraction(parse: Boolean): MediaSource.Factory =
    setting { it.experimentalParseSubtitlesDuringExtraction(parse) }

  override fun setDownloadExecutor(executor: Supplier<ReleasableExecutor>): MediaSource.Factory =
    setting { it.setDownloadExecutor(executor) }

  private fun setting(apply: (MediaSource.Factory) -> Unit): MediaSource.Factory {
    apply(fallback)
    settings += apply
    return this
  }
}

/**
 * The media source factory a frame reader builds a [Media3Readback]'s item with, a [ChosenTrackMediaSourceFactory] of
 * the reader's own beside the one each preview's player builds for itself.
 *
 * It narrows a readback or a thumbnail to the item's first video track, as the player and an export read it.
 * It cuts a clip trimmed before its source ends by the time each frame is shown at. The factory media3's frame
 * extraction builds for itself ends the clip on the first sample stored at or past the trim's end, and a source that
 * stores its frames out of the order they are shown in holds that sample ahead of the last frames before the end.
 *
 * Every call hands back the same factory. Frame extraction runs on one player shared across the process, and media3
 * rebuilds that player whenever a request names another factory. The factory is shared by every reader, so no caller
 * may change a setting on it.
 *
 * @param context Any context of the app the reader runs in.
 */
@InternalFilmstripApi
public fun readbackSourceFactory(context: Context): MediaSource.Factory = ReadbackSources.factoryFor(context)

/**
 * The media source factory a frame reader builds the [index]th picture of a [Media3Readback.mixedIn] with, a
 * [ChosenTrackMediaSourceFactory] of its own beside [readbackSourceFactory] and every other picture's.
 *
 * A readback that mixes pictures reads each one's frame and then the base clip's, one after the other. Naming a
 * factory per picture makes media3 build a fresh player for each, so no picture's first frame is timed against the
 * item read before it. Every call for one [index] hands back the same factory, and no caller may change a setting on
 * it.
 *
 * @param context Any context of the app the reader runs in.
 * @param index Where the picture sits in [Media3Readback.mixedIn].
 */
@InternalFilmstripApi
public fun mixedInReadbackSourceFactory(
  context: Context,
  index: Int,
): MediaSource.Factory = ReadbackSources.mixedInFor(context, index)

private object ReadbackSources {
  private var factory: MediaSource.Factory? = null

  private val mixedIn = mutableListOf<MediaSource.Factory>()

  @Synchronized
  fun factoryFor(context: Context): MediaSource.Factory =
    factory ?: ChosenTrackMediaSourceFactory(context).also { factory = it }

  @Synchronized
  fun mixedInFor(
    context: Context,
    index: Int,
  ): MediaSource.Factory {
    while (mixedIn.size <= index) mixedIn += ChosenTrackMediaSourceFactory(context)
    return mixedIn[index]
  }
}

internal fun playerFactory(
  context: Context,
  chosen: ChosenTracks?,
): DefaultMediaSourceFactory {
  val pictures = BaseLayerExtractors(containerExtractors(chosen?.lone))
  return sourceFactory(context, chosen?.let { ChosenTrackExtractors(pictures, it) } ?: pictures)
}

internal fun exportFactory(
  context: Context,
  lone: LoneTrack?,
): DefaultMediaSourceFactory = sourceFactory(context, BaseLayerExtractors(containerExtractors(lone)))

internal fun copyFactory(
  context: Context,
  lone: LoneTrack?,
): DefaultMediaSourceFactory = sourceFactory(context, containerExtractors(lone))

private fun containerExtractors(lone: LoneTrack?): ExtractorsFactory {
  val extractors =
    DefaultExtractorsFactory()
      .setAdtsExtractorFlags(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
      .setAmrExtractorFlags(AmrExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
  return if (lone == null) extractors else LoneTrackExtractors(extractors, lone)
}

private fun sourceFactory(
  context: Context,
  extractors: ExtractorsFactory,
): DefaultMediaSourceFactory = DefaultMediaSourceFactory(context, extractors).setEnableClippingInMediaPeriod(true)

private class ChosenTrackExtractors(
  private val extractors: ExtractorsFactory,
  private val chosen: ChosenTracks,
) : ExtractorsFactory {
  override fun createExtractors(): Array<Extractor> = extractors.createExtractors().narrowed()

  override fun createExtractors(
    uri: Uri,
    responseHeaders: Map<String, List<String>>,
  ): Array<Extractor> = extractors.createExtractors(uri, responseHeaders).narrowed()

  private fun Array<Extractor>.narrowed(): Array<Extractor> = map { ChosenTrackExtractor(it, chosen) }.toTypedArray()
}

private class ChosenTrackExtractor(
  private val extractor: Extractor,
  private val chosen: ChosenTracks,
) : Extractor by extractor {
  override fun init(output: ExtractorOutput) {
    extractor.init(ChosenTrackOutput(output, chosen))
  }
}

private class ChosenTrackOutput(
  private val output: ExtractorOutput,
  private val chosen: ChosenTracks,
) : ExtractorOutput {
  private val declared = mutableMapOf<Int, TrackOutput>()
  private var videos = 0
  private var audios = 0

  override fun track(
    id: Int,
    type: Int,
  ): TrackOutput =
    declared.getOrPut(id) {
      val kept =
        when (type) {
          C.TRACK_TYPE_VIDEO -> videos++ == 0
          C.TRACK_TYPE_AUDIO -> audios++ == chosen.audioOrdinal
          else -> true
        }
      if (kept) output.track(id, type) else DiscardingTrackOutput()
    }

  override fun endTracks() {
    output.endTracks()
  }

  override fun seekMap(seekMap: SeekMap) {
    output.seekMap(seekMap)
  }
}
