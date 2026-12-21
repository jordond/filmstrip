package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.geometry.Size
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The luma of an upright frame shrunk to [motionSizeOf] its size, each cell the average of what it covers.
 *
 * Luma is weighed by [MotionFigures.LUMA] out of the frame's SDR codes, and a pixel that is not opaque counts for as
 * much as shows of it.
 *
 * @property codes The luma of every cell from 0 to 255, row by row from the top.
 */
@InternalFilmstripApi
public class MotionLuma(
  public val width: Int,
  public val height: Int,
  public val codes: FloatArray,
) {
  init {
    require(codes.size == width * height) { "A ${width}x$height luma has ${width * height} cells, not ${codes.size}." }
  }
}

/**
 * How far each cell of a frame moved since an earlier one.
 *
 * @property x How far right each cell moved, as a fraction of the frame width, row by row from the top.
 * @property y How far down each cell moved, as a fraction of the frame height.
 */
@InternalFilmstripApi
public class MotionField(
  public val width: Int,
  public val height: Int,
  public val x: FloatArray,
  public val y: FloatArray,
)

/**
 * One pass of the search [motionField] makes, in the order of [MotionFigures.SEARCHES].
 *
 * @property level How many times the luma is halved before the pass reads it.
 * @property radius How many steps the pass looks each way from where the last pass ended.
 * @property step How far apart its candidates are, in cells of its own level.
 * @property pull How many codes a candidate costs for each cell it is away from where the last pass ended.
 */
@InternalFilmstripApi
public class MotionSearch(
  public val level: Int,
  public val radius: Int,
  public val step: Float,
  public val pull: Float,
)

/**
 * The numbers [motionField] runs on, which every shader form of it is built from.
 */
@InternalFilmstripApi
public object MotionFigures {
  /**
   * What the red, green and blue codes of a pixel weigh in its luma, which is BT.709's.
   */
  @InternalFilmstripApi
  public val LUMA: List<Float> = listOf(0.2126f, 0.7152f, 0.0722f)

  /**
   * The passes of the search, from coarse to fine.
   */
  @InternalFilmstripApi
  public val SEARCHES: List<MotionSearch> =
    listOf(
      MotionSearch(level = 2, radius = 4, step = 1f, pull = 0.12f),
      MotionSearch(level = 1, radius = 1, step = 1f, pull = 0.05f),
      MotionSearch(level = 0, radius = 1, step = 1f, pull = 0.05f),
      MotionSearch(level = 0, radius = 1, step = 0.5f, pull = 0.05f),
    )

  /**
   * How many cells each way from a cell its match is averaged over.
   */
  @InternalFilmstripApi
  public val WINDOW_RADIUS: Int = 2

  /**
   * The most codes one cell of the window can differ by.
   */
  @InternalFilmstripApi
  public val ERROR_CAP: Float = 40f

  /**
   * How many codes worse than the best a candidate is when its weight falls to 1/e.
   */
  @InternalFilmstripApi
  public val SOFTNESS: Float = 0.6f

  /**
   * How many cells each way from a cell its difference is averaged over before it counts as an error, once the search
   * is done. Detail finer than a cell never lines up with where it was, and this keeps it from reading as a bad match.
   */
  @InternalFilmstripApi
  public val DETAIL_RADIUS: Int = 1

  /**
   * The match error in codes a cell starts to lose its motion at, and the one it has none at.
   */
  @InternalFilmstripApi
  public val POOR_MATCH: ClosedFloatingPointRange<Float> = 5f..10f

  /**
   * The same as [POOR_MATCH], for the error as a share of what it is with no motion at all.
   */
  @InternalFilmstripApi
  public val POOR_GAIN: ClosedFloatingPointRange<Float> = 0.2f..0.4f

  /**
   * The codes added to the error with no motion before [POOR_GAIN] reads it, so noise on a flat wall gains nothing.
   */
  @InternalFilmstripApi
  public val GAIN_FLOOR: Float = 1f

  /**
   * The average match error in codes a frame starts to read as a cut at, and the one it is a cut at.
   */
  @InternalFilmstripApi
  public val CUT_MATCH: ClosedFloatingPointRange<Float> = 2.5f..3.5f

  /**
   * The same as [CUT_MATCH], for the average error as a share of the average with no motion. A frame is a cut by as
   * much as both say.
   */
  @InternalFilmstripApi
  public val CUT_GAIN: ClosedFloatingPointRange<Float> = 0.2f..0.3f

  /**
   * How many cells apart the ones the cut is read off are, each way.
   */
  @InternalFilmstripApi
  public val CUT_STRIDE: Int = 4

  /**
   * How many cells each way from a cell the finished motion is averaged over.
   */
  @InternalFilmstripApi
  public val SMOOTH_RADIUS: Int = 1
}

/**
 * The size a frame of [frame] has its motion measured at, which is wide for a wide or square frame and tall for a tall
 * one.
 */
@InternalFilmstripApi
public fun motionSizeOf(frame: Size): Size =
  if (frame.width >=
    frame.height
  ) {
    Size(MOTION_LONG_SIDE, MOTION_SHORT_SIDE)
  } else {
    Size(MOTION_SHORT_SIDE, MOTION_LONG_SIDE)
  }

/**
 * How far each cell of [shown] moved since [reference].
 *
 * Every cell is matched against the reference in a coarse to fine search. A cell that nothing matches well, or that
 * matches as well where it is, has not moved. Nothing moves across a cut.
 */
@InternalFilmstripApi
public fun motionField(
  reference: MotionLuma,
  shown: MotionLuma,
): MotionField {
  require(reference.width == shown.width && reference.height == shown.height) {
    "A ${shown.width}x${shown.height} frame has no motion from a ${reference.width}x${reference.height} one."
  }
  val before = pyramidOf(reference)
  val after = pyramidOf(shown)
  var level = before.size
  var x = Plane(1, 1)
  var y = Plane(1, 1)
  for (search in MotionFigures.SEARCHES) {
    val (width, height) = after[search.level].let { it.width to it.height }
    if (level != search.level) {
      x = x.enlarged(width, height)
      y = y.enlarged(width, height)
      level = search.level
    }
    val found = search.run(before[search.level], after[search.level], x, y)
    x = found.first
    y = found.second
  }
  return confirmed(before.first(), after.first(), x, y)
}

private class Plane(
  val width: Int,
  val height: Int,
  val cells: FloatArray = FloatArray(width * height),
) {
  fun at(
    x: Float,
    y: Float,
  ): Float {
    val column = x.coerceIn(0f, (width - 1).toFloat())
    val row = y.coerceIn(0f, (height - 1).toFloat())
    val left = floor(column).toInt()
    val top = floor(row).toInt()
    val right = min(left + 1, width - 1)
    val bottom = min(top + 1, height - 1)
    val across = column - left
    val down = row - top
    val upper = cells[top * width + left] * (1 - across) + cells[top * width + right] * across
    val lower = cells[bottom * width + left] * (1 - across) + cells[bottom * width + right] * across
    return upper * (1 - down) + lower * down
  }

  fun halved(): Plane {
    val half = Plane(width / 2, height / 2)
    for (row in 0 until half.height) {
      for (column in 0 until half.width) {
        val corner = row * 2 * width + column * 2
        half.cells[row * half.width + column] =
          (cells[corner] + cells[corner + 1] + cells[corner + width] + cells[corner + width + 1]) / 4f
      }
    }
    return half
  }

  fun enlarged(
    toWidth: Int,
    toHeight: Int,
  ): Plane {
    val large = Plane(toWidth, toHeight)
    if (width == 1) return large
    for (row in 0 until toHeight) {
      for (column in 0 until toWidth) {
        large.cells[row * toWidth + column] = at(column / 2f - 0.25f, row / 2f - 0.25f) * 2f
      }
    }
    return large
  }

  fun averaged(radius: Int): Plane {
    val across = Plane(width, height)
    val both = Plane(width, height)
    val count = (radius * 2 + 1).toFloat()
    for (row in 0 until height) {
      for (column in 0 until width) {
        var sum = 0f
        for (offset in -radius..radius) sum += cells[row * width + (column + offset).coerceIn(0, width - 1)]
        across.cells[row * width + column] = sum / count
      }
    }
    for (row in 0 until height) {
      for (column in 0 until width) {
        var sum = 0f
        for (offset in -radius..radius) sum += across.cells[(row + offset).coerceIn(0, height - 1) * width + column]
        both.cells[row * width + column] = sum / count
      }
    }
    return both
  }
}

private fun pyramidOf(luma: MotionLuma): List<Plane> =
  (1..MotionFigures.SEARCHES.maxOf { it.level }).runningFold(Plane(luma.width, luma.height, luma.codes)) { plane, _ ->
    plane.halved()
  }

private fun differencesOf(
  before: Plane,
  after: Plane,
  x: Plane,
  y: Plane,
  dx: Float = 0f,
  dy: Float = 0f,
): Plane {
  val differences = Plane(after.width, after.height)
  for (row in 0 until after.height) {
    for (column in 0 until after.width) {
      val cell = row * after.width + column
      val match = before.at(column - x.cells[cell] - dx, row - y.cells[cell] - dy)
      differences.cells[cell] = after.cells[cell] - match
    }
  }
  return differences
}

private fun Plane.errors(): Plane {
  for (cell in cells.indices) cells[cell] = min(abs(cells[cell]), MotionFigures.ERROR_CAP)
  return averaged(MotionFigures.WINDOW_RADIUS)
}

private fun Plane.gradedErrors(): Plane = averaged(MotionFigures.DETAIL_RADIUS).errors()

private fun MotionSearch.run(
  before: Plane,
  after: Plane,
  x: Plane,
  y: Plane,
): Pair<Plane, Plane> {
  val side = radius * 2 + 1
  val costs =
    List(side * side) { candidate ->
      val dx = (candidate % side - radius) * step
      val dy = (candidate / side - radius) * step
      val errors = differencesOf(before, after, x, y, dx, dy).errors()
      val cost = pull * sqrt(dx * dx + dy * dy)
      errors.apply { for (cell in cells.indices) cells[cell] += cost }.cells
    }
  val foundX = Plane(after.width, after.height)
  val foundY = Plane(after.width, after.height)
  for (cell in foundX.cells.indices) {
    var best = 0
    for (candidate in costs.indices) if (costs[candidate][cell] < costs[best][cell]) best = candidate
    val column = best % side
    val row = best / side
    var weights = 0f
    var sumX = 0f
    var sumY = 0f
    for (nearRow in (row - 1).coerceAtLeast(0)..(row + 1).coerceAtMost(side - 1)) {
      for (nearColumn in (column - 1).coerceAtLeast(0)..(column + 1).coerceAtMost(side - 1)) {
        val cost = costs[nearRow * side + nearColumn][cell]
        val weight = exp((costs[best][cell] - cost) / MotionFigures.SOFTNESS)
        weights += weight
        sumX += weight * (nearColumn - radius) * step
        sumY += weight * (nearRow - radius) * step
      }
    }
    foundX.cells[cell] = x.cells[cell] + sumX / weights
    foundY.cells[cell] = y.cells[cell] + sumY / weights
  }
  return foundX to foundY
}

private fun confirmed(
  before: Plane,
  after: Plane,
  x: Plane,
  y: Plane,
): MotionField {
  val still = Plane(after.width, after.height)
  val unmoved = differencesOf(before, after, still, still).gradedErrors()
  val matched = differencesOf(before, after, x, y).gradedErrors()
  val kept = 1f - cutOf(unmoved, matched)
  for (cell in x.cells.indices) {
    val error = matched.cells[cell]
    val trust =
      MotionFigures.POOR_MATCH.leftOf(error) *
        MotionFigures.POOR_GAIN.leftOf(error / (unmoved.cells[cell] + MotionFigures.GAIN_FLOOR))
    x.cells[cell] *= trust * kept / after.width
    y.cells[cell] *= trust * kept / after.height
  }
  return MotionField(
    width = after.width,
    height = after.height,
    x = x.averaged(MotionFigures.SMOOTH_RADIUS).cells,
    y = y.averaged(MotionFigures.SMOOTH_RADIUS).cells,
  )
}

private fun cutOf(
  unmoved: Plane,
  matched: Plane,
): Float {
  var stillSum = 0f
  var matchSum = 0f
  var count = 0
  val stride = MotionFigures.CUT_STRIDE
  for (row in stride / 2 until matched.height step stride) {
    for (column in stride / 2 until matched.width step stride) {
      stillSum += unmoved.cells[row * matched.width + column]
      matchSum += matched.cells[row * matched.width + column]
      count++
    }
  }
  if (stillSum == 0f) return 0f
  return (1f - MotionFigures.CUT_MATCH.leftOf(matchSum / count)) *
    (1f - MotionFigures.CUT_GAIN.leftOf(matchSum / stillSum))
}

private fun ClosedFloatingPointRange<Float>.leftOf(value: Float): Float =
  ((endInclusive - value) / (endInclusive - start)).coerceIn(0f, 1f)

private const val MOTION_LONG_SIDE = 192
private const val MOTION_SHORT_SIDE = 108
