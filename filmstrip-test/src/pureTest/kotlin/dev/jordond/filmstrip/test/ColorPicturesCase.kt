package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size

/**
 * What the colour picture suites share: the readers that walk a written file's chunks and boxes.
 */
abstract class ColorPicturesCase {
  internal companion object {
    // The signature and the IHDR chunk come first.
    const val COLOR_CHUNK_OFFSET = 33
    const val BIT_DEPTH = 8
    const val COLOR_TYPE = 9
    const val RGBA = 6
    const val SEQUENCE_HEADER_OBU = 0x0A
    val AV1_SIZE = Size(8, 8)
    val HEVC_SIZE = Size(64, 64)

    // The hvcC fields ahead of its parameter set arrays, and the HEVC codes it and the codestream carry.
    const val HVCC_ARRAYS_OFFSET = 23
    const val MAIN_STILL_PICTURE = 3
    const val CHROMA_420 = 1
    const val VPS = 32
    const val SPS = 33
    const val PPS = 34
    const val IDR_N_LP = 20
    val SIXTEEN_BIT_MID_RANGE = 0x4000..0xC000
  }
}
