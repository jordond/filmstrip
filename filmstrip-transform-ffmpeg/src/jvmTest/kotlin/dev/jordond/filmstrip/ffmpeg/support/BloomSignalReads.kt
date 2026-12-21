package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.effects.filters.bloom.Bloom
import dev.jordond.filmstrip.effects.filters.bloom.BloomParams
import dev.jordond.filmstrip.effects.filters.bloom.BloomSignal
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThan

internal const val BLOOM_LUMA_CODES = 1.0
internal const val BLOOM_CHROMA_CODES = 1.0

internal fun bloomReads(
  frame: Yuv420Frame,
  plain: Yuv420Frame,
  bloom: Bloom,
  extra: List<Pair<Int, Int>> = emptyList(),
): List<FilmRead> {
  val params = BloomParams.of(bloom)
  val glow = BloomSignal.glow(frame.width, frame.height, params) { x, y -> plain.gbrapAt(x, y) }
  return planeReads(
    frame,
    readPointsOf(frame.width, frame.height) + extra,
    BLOOM_LUMA_CODES,
    BLOOM_CHROMA_CODES,
  ) { x, y ->
    val (red, green, blue) = plain.gbrapAt(x, y)
    planeCodesOf(BloomSignal.bloomed(red, green, blue, glow.at(x, y), params))
  }
}

internal fun assertBloomLanded(
  frame: Yuv420Frame,
  plain: Yuv420Frame,
  bloom: Bloom,
  extra: List<Pair<Int, Int>> = emptyList(),
) = bloomReads(frame, plain, bloom, extra).forEach { read ->
  withClue(read.label) { read.miss shouldBeLessThan read.limit }
}
