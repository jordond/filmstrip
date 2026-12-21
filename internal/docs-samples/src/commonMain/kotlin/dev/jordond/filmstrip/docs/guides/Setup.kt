package dev.jordond.filmstrip.docs.guides

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.allBackends
import dev.jordond.filmstrip.exportBackend
import dev.jordond.filmstrip.player.playerBackend

internal fun setupAll(): Filmstrip {
  // region setup-all
  val filmstrip = Filmstrip()
  // endregion
  return filmstrip
}

internal fun setupExplicit(): Filmstrip {
  // region setup-explicit
  val filmstrip =
    Filmstrip {
      autoRegister(false)
      allBackends()
    }
  // endregion
  return filmstrip
}

internal fun setupExportOnly(): Filmstrip {
  // region setup-export-only
  val filmstrip =
    Filmstrip {
      autoRegister(false)
      exportBackend()
    }
  // endregion
  return filmstrip
}

internal fun setupPlayerOnly(): Filmstrip {
  // region setup-player
  val filmstrip =
    Filmstrip {
      autoRegister(false)
      playerBackend()
    }
  // endregion
  return filmstrip
}

@OptIn(ExperimentalFilmstripApi::class)
internal fun setupMultiInput(): Filmstrip {
  // region setup-multi-input
  val filmstrip =
    Filmstrip {
      videoPipeline(VideoPipeline.MultiInput)
    }
  // endregion
  return filmstrip
}
