package dev.jordond.filmstrip.ffmpeg.internal.process

import kotlinx.io.files.Path

internal expect fun createPrivateDirectory(root: Path): Path

internal expect fun createPrivateFile(
  root: Path,
  prefix: String,
  extension: String,
): Path
