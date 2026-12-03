package dev.jordond.filmstrip

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.PlayerConfig
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class ComponentsReachFactoriesTest {
  @Test
  fun previewHandsItsComponentsToThePlayerEngineFactory() {
    val resolver = HostResolver()
    var seen: FilmstripComponents? = null
    val filmstrip =
      Filmstrip {
        addEffectResolver(resolver)
        addPlayerEngineFactory { _, components ->
          seen = components
          null
        }
      }

    filmstrip.preview(oneClip(), PlayerConfig())

    seen.shouldNotBeNull().effectResolvers shouldContain resolver
  }

  @Test
  fun aFrameHandsItsComponentsToTheThumbnailSourceFactory() =
    runTest {
      val resolver = HostResolver()
      var seen: FilmstripComponents? = null
      val filmstrip =
        Filmstrip {
          addEffectResolver(resolver)
          addThumbnailSourceFactory { _, components ->
            seen = components
            null
          }
        }

      filmstrip.frame(oneClip(), 0.milliseconds)

      seen.shouldNotBeNull().effectResolvers shouldContain resolver
    }

  private fun oneClip(): Composition = compositionOf { clip(MediaSource.ofPath("/fixtures/clip.mp4")) }

  private class HostResolver : EffectResolver {
    override fun resolve(
      spec: EffectSpec,
      capabilities: RenderCapabilities,
      attributes: Attributes,
    ): EffectResolution? = null
  }
}
