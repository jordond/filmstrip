package dev.jordond.filmstrip.media

import kotlinx.io.files.Path

internal expect fun plantSymlink(
  link: Path,
  target: Path,
)
