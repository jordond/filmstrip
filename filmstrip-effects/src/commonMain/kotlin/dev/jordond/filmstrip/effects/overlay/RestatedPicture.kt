package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.YcbcrCoding
import dev.jordond.filmstrip.picture.heif.RestatedColor
import dev.jordond.filmstrip.picture.heif.RestatedHeif
import dev.jordond.filmstrip.picture.heif.heifWithRestatedColor

internal fun restated(
  bytes: ByteArray,
  coding: YcbcrCoding,
  matrix: Int,
  fullRange: Boolean? = null,
): RestatedHeif {
  val primaries = coding.primaries.takeIf { it in 0..MAX_CODE_POINT } ?: UNSPECIFIED
  val restate = RestatedColor(matrix, primaries, fullRange, nclx = true)
  return heifWithRestatedColor(bytes) { _, _, _ -> restate }
}

private const val MAX_CODE_POINT = 255
private const val UNSPECIFIED = 2
