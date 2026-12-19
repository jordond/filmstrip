package dev.jordond.filmstrip.media3.internal.preview

import android.content.Context
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.transformer.ExoPlayerAssetLoader
import dev.jordond.filmstrip.media3.internal.bounds.BaseLayerExtractors
import dev.jordond.filmstrip.media3.internal.bounds.LoneTrack
import dev.jordond.filmstrip.media3.internal.bounds.LoneTrackExtractors
import io.kotest.matchers.maps.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import java.lang.reflect.Modifier
import kotlin.test.Test

class SourceFactorySettingsTest {
  private val context = mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it }

  @Test
  fun `an export and a copy read through the settings the asset loader gives its own factory`() {
    val own =
      ExoPlayerAssetLoader.Factory::class.java
        .getDeclaredMethod("createMediaSourceFactory", Context::class.java, Boolean::class.javaPrimitiveType)
        .apply { isAccessible = true }
        .invoke(null, context, false)
        .settings()

    own.shouldNotBeEmpty()
    (LoneTrack.entries + null).forEach { lone ->
      copyFactory(context, lone).settings() shouldBe own
      exportFactory(context, lone).settings() shouldBe own
    }
  }

  private fun Any.settings(): Map<String, Any?> {
    val loader = checkNotNull((this as DefaultMediaSourceFactory).field("delegateFactoryLoader"))
    val extractors = unwrapped(checkNotNull(loader.field("extractorsFactory")))
    return listOf(this, loader, extractors as DefaultExtractorsFactory)
      .flatMap { owner ->
        owner.javaClass.declaredFields
          .filter { !Modifier.isStatic(it.modifiers) && it.type.isPrimitive }
          .map { "${owner.javaClass.simpleName}.${it.name}" to owner.field(it.name) }
      }.toMap()
  }

  private fun unwrapped(factory: Any): Any =
    when (factory) {
      is BaseLayerExtractors -> unwrapped(factory.extractors)
      is LoneTrackExtractors -> unwrapped(factory.extractors)
      else -> factory
    }

  private fun Any.field(name: String): Any? = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
}
