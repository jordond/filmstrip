package dev.jordond.filmstrip.picture

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlin.test.Test

class PictureColorFromDecodedCicpTest {
  @Test
  fun displayP3IsNamed() {
    pictureColorFromDecodedCicp(P3_PRIMARIES, SRGB_TRANSFER, RGB_MATRIX, true).shouldNotBeNull()
  }

  @Test
  fun pqIsNamed() {
    pictureColorFromDecodedCicp(BT2020_PRIMARIES, PQ_TRANSFER, RGB_MATRIX, true).shouldNotBeNull()
  }

  @Test
  fun srgbLandsAsUntagged() {
    pictureColorFromDecodedCicp(SRGB_PRIMARIES, SRGB_TRANSFER, RGB_MATRIX, true).shouldBeNull()
  }

  @Test
  fun anUnspecifiedPrimariesOrTransferLandsAsUntagged() {
    pictureColorFromDecodedCicp(UNSPECIFIED, SRGB_TRANSFER, RGB_MATRIX, true).shouldBeNull()
    pictureColorFromDecodedCicp(P3_PRIMARIES, UNSPECIFIED, RGB_MATRIX, true).shouldBeNull()
  }

  @Test
  fun aCodePointThisLibraryDoesNotEvaluateLandsAsUntagged() {
    pictureColorFromDecodedCicp(P3_PRIMARIES, UNSUPPORTED_TRANSFER, RGB_MATRIX, true).shouldBeNull()
  }

  private companion object {
    const val SRGB_PRIMARIES = 1
    const val P3_PRIMARIES = 12
    const val BT2020_PRIMARIES = 9
    const val SRGB_TRANSFER = 13
    const val PQ_TRANSFER = 16
    const val UNSUPPORTED_TRANSFER = 200
    const val UNSPECIFIED = 2
    const val RGB_MATRIX = 0
  }
}
