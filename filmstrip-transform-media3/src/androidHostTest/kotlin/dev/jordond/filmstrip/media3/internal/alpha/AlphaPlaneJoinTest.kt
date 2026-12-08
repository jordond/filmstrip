package dev.jordond.filmstrip.media3.internal.alpha

import io.kotest.matchers.shouldBe
import kotlin.test.Test

class AlphaPlaneJoinTest {
  private val decoded = mutableListOf<Long>()
  private var seeks = 0

  @Test
  fun `a frame the alpha stream carries nothing for reads opaque and not a neighbour's alpha`() {
    val join = join(frames { if (it == 3) null else payload(it, key = it == 0) })

    codeAt(join, 2) shouldBe 2
    codeAt(join, 3) shouldBe OPAQUE
    codeAt(join, 4) shouldBe 4
  }

  @Test
  fun `a time past the last payload reads opaque`() {
    val join = join(frames { payload(it, key = it == 0) })

    codeAt(join, 9) shouldBe 9
    join.planeAt(65 * FRAME_US).codes[0].toInt() and 0xFF shouldBe OPAQUE
  }

  @Test
  fun `a time between two frames reads opaque and a time within the container tick reads the frame`() {
    val join = join(frames { payload(it, key = it == 0) })

    join.planeAt(5 * FRAME_US + FRAME_US / 2).codes[0].toInt() and 0xFF shouldBe OPAQUE
    join.planeAt(6 * FRAME_US + 3).codes[0].toInt() and 0xFF shouldBe 6
  }

  @Test
  fun `a jump far ahead seeks to the key before it and decodes only from there`() {
    val join = join(frames { payload(it, key = it % 10 == 0) })

    codeAt(join, 0) shouldBe 0
    decoded.clear()
    codeAt(join, 47) shouldBe 47

    seeks shouldBe 2
    decoded shouldBe (40L..47L).map { it * FRAME_US }
  }

  @Test
  fun `a step to the next frame decodes that frame only`() {
    val join = join(frames { payload(it, key = it == 0) })

    codeAt(join, 4) shouldBe 4
    seeks shouldBe 1
    decoded.clear()
    codeAt(join, 5) shouldBe 5

    seeks shouldBe 1
    decoded shouldBe listOf(5 * FRAME_US)
  }

  private fun codeAt(
    join: AlphaPlaneJoin,
    frame: Int,
  ): Int = join.planeAt(frame * FRAME_US).codes[0].toInt() and 0xFF

  private fun frames(make: (Int) -> AlphaPayload?): List<AlphaPayload> =
    List(COUNT) { make(it) ?: AlphaPayload(it * FRAME_US, false, null) }

  private fun payload(
    frame: Int,
    key: Boolean,
  ) = AlphaPayload(frame * FRAME_US, key, byteArrayOf(frame.toByte()))

  private fun join(frames: List<AlphaPayload>): AlphaPlaneJoin {
    val payloads =
      object : AlphaPayloads {
        var at = 0

        override fun peek(): AlphaPayload? = frames.getOrNull(at)

        override fun next(): AlphaPayload? = frames.getOrNull(at)?.also { at += 1 }

        override fun seekTo(sourceUs: Long) {
          seeks += 1
          at = frames.indexOfLast { it.timeUs <= sourceUs && it.isKey }.coerceAtLeast(0)
        }
      }
    return AlphaPlaneJoin(
      payloads,
      decode = { payload ->
        decoded += payload.timeUs
        AlphaPlane(1, 1, payload.timeUs, byteArrayOf(checkNotNull(payload.bytes)[0]))
      },
      flush = {},
      opaque = { time -> AlphaPlane(1, 1, time, byteArrayOf(OPAQUE.toByte())) },
    )
  }

  private companion object {
    const val FRAME_US = 100_000L
    const val COUNT = 60
    const val OPAQUE = 255
  }
}
