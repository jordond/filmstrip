package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size

public class HeifAlphaPlane(
  public val itemType: String,
  public val configuration: ByteArray,
  public val codestream: ByteArray,
  public val size: Size,
  public val premultiplied: Boolean = false,
  public val bitDepth: Int = 8,
)
