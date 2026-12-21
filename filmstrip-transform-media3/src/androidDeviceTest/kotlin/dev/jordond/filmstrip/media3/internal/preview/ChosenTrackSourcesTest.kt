package dev.jordond.filmstrip.media3.internal.preview

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.ExoPlayerAssetLoader
import com.google.common.base.Supplier
import dev.jordond.filmstrip.media3.Media3ExportProbe
import dev.jordond.filmstrip.media3.internal.bounds.BaseLayerExtractors
import dev.jordond.filmstrip.media3.internal.bounds.ChosenTracks
import dev.jordond.filmstrip.media3.internal.bounds.LoneTrack
import dev.jordond.filmstrip.media3.internal.bounds.LoneTrackExtractors
import io.kotest.matchers.maps.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertFailsWith

@UnstableApi
class ChosenTrackSourcesTest {
  private val probe = Media3ExportProbe()
  private val context: Context = probe.context

  @Test
  fun anItemWithNoChosenTrackIsBuiltTheWayCompositionPlayerBuildsItsOwn() {
    val supplier =
      CompositionPlayer.Builder::class.java
        .getDeclaredField("mediaSourceFactorySupplier")
        .apply { isAccessible = true }
        .get(CompositionPlayer.Builder(context)) as Supplier<*>

    val own = settingsOf(supplier.get()!!)

    own.shouldNotBeEmpty()
    settingsOf(playerFactory(context, null)) shouldBe own
  }

  @Test
  fun anExportReadsThroughTheFactoryTheAssetLoaderBuildsItsOwn() {
    val own =
      settingsOf(
        ExoPlayerAssetLoader.Factory::class.java
          .getDeclaredMethod("createMediaSourceFactory", Context::class.java, Boolean::class.javaPrimitiveType)
          .apply { isAccessible = true }
          .invoke(null, context, false)!!,
      )

    own.shouldNotBeEmpty()
    (LoneTrack.entries + null).forEach { lone ->
      settingsOf(copyFactory(context, lone)) shouldBe own
      settingsOf(exportFactory(context, lone)) shouldBe own
    }
  }

  @Test
  fun aSettingHandedToTheFactoryReachesTheSourceOfAnItemWithAChosenTrack() {
    val factory = ChosenTrackMediaSourceFactory(context)
    factory.setDrmSessionManagerProvider { item -> throw ProviderAsked(item.localConfiguration?.uri) }
    val uri = Uri.fromFile(probe.fixtureFile())
    val item =
      MediaItem
        .Builder()
        .setUri(uri)
        .setTag(ChosenTracks(audioOrdinal = 0, track = 0, lone = LoneTrack.Video))
        .build()

    assertFailsWith<ProviderAsked> { factory.createMediaSource(item) }.uri shouldBe uri
  }

  @Test
  fun everyFrameReaderIsHandedTheSameFactory() {
    readbackSourceFactory(context) shouldBeSameInstanceAs readbackSourceFactory(context.applicationContext)
  }

  @Test
  fun aFrameReadersSourceCutsATrimByTheTimeAFrameIsShownAt() {
    val trimmed = trimmedItem(TRIM_END_MS)

    val source = readbackSourceFactory(context).createMediaSource(trimmed)

    source.canUpdateMediaItem(trimmedItem(TRIM_END_MS * 2)) shouldBe true
    DefaultMediaSourceFactory(context)
      .createMediaSource(trimmed)
      .canUpdateMediaItem(trimmedItem(TRIM_END_MS * 2)) shouldBe false
  }

  private fun trimmedItem(endMs: Long): MediaItem =
    MediaItem
      .Builder()
      .setUri(Uri.fromFile(probe.fixtureFile()))
      .setTag(ChosenTracks(audioOrdinal = 0, track = 0, lone = LoneTrack.Video))
      .setClippingConfiguration(
        MediaItem.ClippingConfiguration
          .Builder()
          .setEndPositionMs(endMs)
          .build(),
      ).build()

  private class ProviderAsked(
    val uri: Uri?,
  ) : RuntimeException()

  private fun settingsOf(root: Any): Map<String, String> {
    val settings = sortedMapOf<String, String>()
    val seen = IdentityHashMap<Any, Unit>()

    fun walk(
      value: Any?,
      path: String,
      depth: Int,
    ) {
      when {
        value == null -> {
          settings[path] = "null"
        }
        value is Number || value is Boolean || value is String || value is Enum<*> -> {
          settings[path] = value.toString()
        }
        value is BaseLayerExtractors -> {
          walk(value.extractors, path, depth)
        }
        value is LoneTrackExtractors -> {
          walk(value.extractors, path, depth)
        }
        value is Map<*, *> -> {
          settings[path] = "map of ${value.size}"
        }
        !value.javaClass.name.startsWith(MEDIA3) || depth == MAX_DEPTH || seen.put(value, Unit) != null -> {
          settings[path] = value.javaClass.name.substringBefore("$$")
        }
        else -> {
          var type: Class<*>? = value.javaClass
          while (type != null && type.name.startsWith(MEDIA3)) {
            type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.forEach { field ->
              field.isAccessible = true
              walk(field.get(value), "$path.${field.name}", depth + 1)
            }
            type = type.superclass
          }
        }
      }
    }

    walk(root, root.javaClass.simpleName, 0)
    return settings
  }

  private companion object {
    const val MEDIA3 = "androidx.media3."
    const val MAX_DEPTH = 4
    const val TRIM_END_MS = 500L
  }
}
