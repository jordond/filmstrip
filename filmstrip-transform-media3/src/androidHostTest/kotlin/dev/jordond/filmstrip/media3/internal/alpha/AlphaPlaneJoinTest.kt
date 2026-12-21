package dev.jordond.filmstrip.media3.internal.alpha

import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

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

  @Test
  fun `planes the decoder hands out late and out of stored order are read at their own times`() {
    val join = reordered()

    for (frame in 0 until RAMP_COUNT) codeAt(join, frame) shouldBe frame
    seeks shouldBe 1
  }

  @Test
  fun `a reordered stream reads a frame off a key and the last one and then goes back`() {
    val join = reordered()

    for (frame in listOf(7, 22, RAMP_COUNT - 1, 3, RAMP_COUNT - 1, 0)) codeAt(join, frame) shouldBe frame
  }

  @Test
  fun `a time between two frames of a reordered stream reads opaque and loses neither`() {
    val join = reordered()

    codeAt(join, 5) shouldBe 5
    join.planeAt(5 * FRAME_US + FRAME_US / 2).codes[0].toInt() and 0xFF shouldBe OPAQUE
    codeAt(join, 6) shouldBe 6
    seeks shouldBe 1
    join.planeAt(RAMP_COUNT * FRAME_US).codes[0].toInt() and 0xFF shouldBe OPAQUE
  }

  @Test
  fun `a reordered frame with no alpha reads opaque and its neighbours read theirs`() {
    val join = reordered { it == 5 }

    for (frame in 0 until RAMP_COUNT) codeAt(join, frame) shouldBe if (frame == 5) OPAQUE else frame
  }

  @Test
  fun `a decoder that hands out nothing is fed no more than the reorder allows`() {
    val join = reordered(delay = Int.MAX_VALUE)

    assertFailsWith<Stalled> { codeAt(join, 0) }
    decoded.size shouldBe ALPHA_REORDER_FRAMES
  }

  private class Stalled : RuntimeException()

  private class FakeDecoder(
    private val delay: Int,
    private val offered: (AlphaPayload) -> Unit,
  ) : AlphaDecoder {
    private val held = mutableListOf<AlphaPayload>()
    private var ended = false
    private var empty = 0

    override val drained: Boolean get() = ended && held.isEmpty()

    override fun arm() {
      empty = 0
    }

    override fun offer(payload: AlphaPayload): Boolean {
      offered(payload)
      held += payload
      return true
    }

    override fun end(): Boolean {
      ended = true
      return true
    }

    override fun take(): AlphaPlane? {
      if (held.isEmpty() || (held.size <= delay && !ended)) {
        if (++empty > STALL_TAKES) throw Stalled()
        return null
      }
      val first = held.minBy { it.timeUs }
      held -= first
      return AlphaPlane(1, 1, first.timeUs, byteArrayOf(checkNotNull(first.bytes)[0]))
    }

    override fun flush() {
      held.clear()
      ended = false
    }
  }

  private fun reordered(
    delay: Int = 2,
    bare: (Int) -> Boolean = { false },
  ): AlphaPlaneJoin {
    val stored =
      listOf(0) + (KEYS until RAMP_COUNT step KEYS).flatMap { listOf(it, it - 2, it - 3, it - 1) } + (RAMP_COUNT - 1)
    val frames =
      stored.map {
        AlphaPayload(
          it * FRAME_US,
          it % KEYS == 0,
          byteArrayOf(it.toByte()).takeUnless { _ ->
            bare(it)
          },
        )
      }
    return join(frames, delay, ALPHA_REORDER_FRAMES)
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

  private fun join(
    frames: List<AlphaPayload>,
    delay: Int = 0,
    reorder: Int = 0,
  ): AlphaPlaneJoin {
    val payloads =
      object : AlphaPayloads {
        var at = 0
        var keyUs = 0L

        override fun peek(): AlphaPayload? {
          while (frames.getOrNull(at)?.let { it.timeUs < keyUs } == true) at += 1
          return frames.getOrNull(at)
        }

        override fun next(): AlphaPayload? = peek()?.also { at += 1 }

        override fun seekTo(sourceUs: Long) {
          seeks += 1
          at = frames.indexOfLast { it.timeUs <= sourceUs && it.isKey }.coerceAtLeast(0)
          keyUs = frames[at].timeUs
        }
      }
    return AlphaPlaneJoin(
      payloads,
      FakeDecoder(delay) { decoded += it.timeUs },
      reorder,
      opaque = { time -> AlphaPlane(1, 1, time, byteArrayOf(OPAQUE.toByte())) },
    )
  }

  private companion object {
    const val FRAME_US = 100_000L
    const val COUNT = 60
    const val OPAQUE = 255
    const val RAMP_COUNT = 30
    const val KEYS = 4
    const val STALL_TAKES = 40
  }
}
