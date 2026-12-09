package dev.jordond.filmstrip.docs.guides

import android.content.Context
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.installContext
import dev.jordond.filmstrip.media3.Media3Config
import dev.jordond.filmstrip.media3.Media3Pipeline
import dev.jordond.filmstrip.media3.media3Backend
import dev.jordond.filmstrip.player.playerBackend

internal fun setupAndroid(context: Context): Filmstrip {
  // region setup-android-context
  Filmstrip.installContext(context)
  val filmstrip = Filmstrip()
  // endregion
  return filmstrip
}

internal fun setupMedia3(): Filmstrip {
  // region setup-media3
  val filmstrip =
    Filmstrip {
      autoRegister(false)
      media3Backend()
      playerBackend()
    }
  // endregion
  return filmstrip
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun setupMedia3FrameProcessor(): Filmstrip {
  // region setup-media3-frame-processor
  val filmstrip =
    Filmstrip {
      media3Backend(Media3Config(pipeline = Media3Pipeline.FrameProcessor))
      playerBackend()
    }
  // endregion
  return filmstrip
}
