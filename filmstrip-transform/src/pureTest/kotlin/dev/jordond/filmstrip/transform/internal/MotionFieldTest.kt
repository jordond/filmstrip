package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.geometry.Size
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.random.Random
import kotlin.test.Test

class MotionFieldTest {
  private val wide = motionSizeOf(Size(1920, 1080))

  @Test
  fun `a tall frame is measured on its side`() {
    motionSizeOf(Size(1920, 1080)) shouldBe Size(192, 108)
    motionSizeOf(Size(1080, 1080)) shouldBe Size(192, 108)
    motionSizeOf(Size(1080, 1920)) shouldBe Size(108, 192)
  }

  @Test
  fun `a shifted picture moves by its shift`() {
    listOf(0f, 1f, 3.4f, 3.5f, 8f, 15f).forEach { shift ->
      val field = motionField(picture(wide), picture(wide, dx = shift))

      withClue("$shift cells across") {
        middleOf(field, field.x, wide.width) shouldBe (shift plusOrMinus HALF_CELL)
        middleOf(field, field.y, wide.height) shouldBe (0f plusOrMinus HALF_CELL)
      }
    }
  }

  @Test
  fun `a hard detailed picture keeps its motion`() {
    listOf(1.2f, 3.8f, 6.3f).forEach { shift ->
      val field = motionField(detailed(shift = 0f), detailed(shift))

      withClue("$shift cells across") {
        middleOf(field, field.x, wide.width) shouldBe (shift plusOrMinus HALF_CELL)
      }
    }
  }

  @Test
  fun `nothing moves across a cut between hard detailed pictures`() {
    largestOf(motionField(detailed(shift = 0f), detailed(shift = 0f, seed = 9))) shouldBe 0f
  }

  @Test
  fun `motion up and to the left is negative on a tall frame`() {
    val tall = motionSizeOf(Size(1080, 1920))
    val field = motionField(picture(tall), picture(tall, dx = -2.5f, dy = -6f))

    middleOf(field, field.x, tall.width) shouldBe (-2.5f plusOrMinus HALF_CELL)
    middleOf(field, field.y, tall.height) shouldBe (-6f plusOrMinus HALF_CELL)
  }

  @Test
  fun `two halves moving apart each keep their own motion`() {
    val left = picture(wide, dx = -5f)
    val right = picture(wide, dx = 5f)
    val apart =
      MotionLuma(
        wide.width,
        wide.height,
        FloatArray(left.codes.size) { if (it % wide.width < wide.width / 2) left.codes[it] else right.codes[it] },
      )

    val field = motionField(picture(wide), apart)

    middleOf(field, field.x, wide.width, columns = 16 until 80) shouldBe (-5f plusOrMinus HALF_CELL)
    middleOf(field, field.x, wide.width, columns = 112 until 176) shouldBe (5f plusOrMinus HALF_CELL)
  }

  @Test
  fun `a flat picture does not move`() {
    val flat = MotionLuma(wide.width, wide.height, FloatArray(wide.width * wide.height) { 90f })

    largestOf(motionField(flat, flat)) shouldBe (0f plusOrMinus 1e-6f)
  }

  @Test
  fun `a still picture does not move under noise`() {
    val noise = Random(4)
    val still = picture(wide)
    val noisy =
      MotionLuma(wide.width, wide.height, FloatArray(still.codes.size) { still.codes[it] + noise.nextFloat() - 0.5f })

    largestOf(motionField(still, noisy)) shouldBeLessThan HALF_CELL
  }

  @Test
  fun `nothing moves across a cut`() {
    (1..4).forEach { seed ->
      largestOf(motionField(picture(wide, seed = seed), picture(wide, seed = seed + 10))) shouldBe 0f
    }
  }

  private fun detailed(
    shift: Float,
    seed: Int = 1,
  ): MotionLuma {
    val fine = picture(Size(wide.width * FINE, wide.height * FINE), dx = shift * FINE, seed = seed, amount = 1.5f)
    return MotionLuma(
      wide.width,
      wide.height,
      FloatArray(wide.width * wide.height) { index ->
        val left = index % wide.width * FINE
        val top = index / wide.width * FINE
        (0 until FINE * FINE)
          .map { fine.codes[(top + it / FINE) * fine.width + left + it % FINE] }
          .average()
          .toFloat()
      },
    )
  }

  private fun picture(
    size: Size,
    dx: Float = 0f,
    dy: Float = 0f,
    seed: Int = 1,
    amount: Float = 1f,
  ): MotionLuma {
    val layers = LAYERS.map { (cell, codes) -> Layer(cell, codes * amount, Random(seed * 100 + cell.toInt())) }
    return MotionLuma(
      size.width,
      size.height,
      FloatArray(size.width * size.height) { index ->
        val x = index % size.width - dx
        val y = index / size.width - dy
        (128f + layers.sumOf { it.at(x, y).toDouble() }.toFloat()).coerceIn(0f, 255f)
      },
    )
  }

  private class Layer(
    private val cell: Float,
    private val amount: Float,
    random: Random,
  ) {
    private val grid = FloatArray(GRID * GRID) { random.nextFloat() * 2f - 1f }

    fun at(
      x: Float,
      y: Float,
    ): Float {
      val column = x / cell + MARGIN
      val row = y / cell + MARGIN
      val left = floor(column).toInt()
      val top = floor(row).toInt()
      val across = column - left
      val down = row - top
      val upper = grid[top * GRID + left] * (1 - across) + grid[top * GRID + left + 1] * across
      val lower = grid[(top + 1) * GRID + left] * (1 - across) + grid[(top + 1) * GRID + left + 1] * across
      return amount * (upper * (1 - down) + lower * down)
    }
  }

  private fun middleOf(
    field: MotionField,
    plane: FloatArray,
    side: Int,
    columns: IntRange = 24 until field.width - 24,
  ): Float {
    val inside =
      (24 until field.height - 24).flatMap { row -> columns.map { plane[row * field.width + it] * side } }.sorted()
    return inside[inside.size / 2]
  }

  private fun largestOf(field: MotionField): Float =
    field.x.indices.maxOf { max(abs(field.x[it]) * field.width, abs(field.y[it]) * field.height) }

  private companion object {
    const val HALF_CELL = 0.5f
    const val FINE = 4
    const val GRID = 340
    const val MARGIN = 12
    val LAYERS = listOf(12f to 50f, 4f to 40f, 2.5f to 30f)
  }
}
