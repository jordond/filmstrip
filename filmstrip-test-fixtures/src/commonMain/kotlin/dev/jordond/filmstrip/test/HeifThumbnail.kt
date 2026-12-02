package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size

public class HeifThumbnail(
  public val itemType: String,
  public val configuration: ByteArray,
  public val codestream: ByteArray,
  public val size: Size,
)
