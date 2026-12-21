package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.FilmstripBuild
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.FilmstripRegistrar
import dev.jordond.filmstrip.RegistrarId
import dev.jordond.filmstrip.effects.builtInEffects
import dev.jordond.filmstrip.transform.internal.compiledTransformVersion

/**
 * Registers the preview backend, so `preview` and effect-applied frames work.
 *
 * The player registers itself when this artifact is a dependency, so a builder only calls this with discovery turned
 * off. Without it `preview` returns a player whose state reports the missing artifact. The built-in effect catalogue
 * is registered too. A second call on the same builder does nothing.
 */
public fun FilmstripBuilder.playerBackend(): FilmstripBuilder = install(PlayerRegistrar())

internal class PlayerRegistrar : FilmstripRegistrar {
  override val id: RegistrarId = RegistrarId("filmstrip-player")

  override fun version(): String = FilmstripBuild.COMPILED_VERSION

  override fun transformVersion(): String = compiledTransformVersion()

  override fun register(builder: FilmstripBuilder) {
    val playback = platformPlayback(builder)
    builder
      .builtInEffects()
      .addPlayerEngineFactory { config, components -> playback.createPlayerEngine(config, components) }
      .addThumbnailSourceFactory { request, components -> playback.createThumbnailSource(request, components) }
  }
}
