@file:OptIn(ExperimentalForeignApi::class)

package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.geometry.Size
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVURLAsset
import platform.Foundation.NSURL
import kotlin.math.abs
import kotlin.time.Duration

internal val WIPE_SIZE = Size(320, 180)
internal const val WIPE_GAP = 0
internal const val WIPE_HALF_PIXEL = 0.5f
internal const val WIPE_MISSES_SHOWN = 5
private const val LUMA_RED = 2126
private const val LUMA_GREEN = 7152
private const val LUMA_BLUE = 722
private const val LUMA_SCALE = 10000
private const val LUMA_HALF = 5000

internal fun drawn(
  kind: TransitionKind,
  laterPx: Int,
  earlierPx: Int,
  earlier: Luma,
  later: Luma,
): Luma {
  val from = kind.from
  val extent = from.extentIn(WIPE_SIZE)
  val (dx, dy) = from.travel()
  val laterShift = if (kind is TransitionKind.Wipe) 0 else laterPx - extent
  val earlierShift = if (kind is TransitionKind.Push) earlierPx else 0
  return Luma(WIPE_SIZE.width, WIPE_SIZE.height) { x, y ->
    if (from.reveals(x, y, laterPx)) {
      later.sample(x - dx * laterShift, y - dy * laterShift)
    } else {
      earlier.sample(x - dx * earlierShift, y - dy * earlierShift)
    }
  }
}

internal fun TransitionEdge.reveals(
  x: Int,
  y: Int,
  px: Int,
): Boolean =
  when (this) {
    TransitionEdge.Start -> x < px
    TransitionEdge.End -> x >= WIPE_SIZE.width - px
    TransitionEdge.Top -> y < px
    TransitionEdge.Bottom -> y >= WIPE_SIZE.height - px
  }

internal fun TransitionEdge.travel(): Pair<Int, Int> =
  when (this) {
    TransitionEdge.Start -> 1 to 0
    TransitionEdge.End -> -1 to 0
    TransitionEdge.Top -> 0 to 1
    TransitionEdge.Bottom -> 0 to -1
  }

internal fun TransitionEdge.extentIn(size: Size): Int =
  if (this == TransitionEdge.Start || this == TransitionEdge.End) size.width else size.height

internal val TransitionKind.from: TransitionEdge
  get() =
    when (this) {
      is TransitionKind.Wipe -> from
      is TransitionKind.Slide -> from
      is TransitionKind.Push -> from
      else -> error("$this has no edge")
    }

internal fun assertFrameNear(
  read: Luma,
  expected: Luma,
  tolerance: Int,
  what: String,
) {
  read.width shouldBe expected.width
  read.height shouldBe expected.height
  val misses = mutableListOf<String>()
  for (y in 0 until read.height) {
    for (x in 0 until read.width) {
      if (abs(read[x, y] - expected[x, y]) > tolerance) misses += "($x,$y) read ${read[x, y]} not ${expected[x, y]}"
    }
  }
  withClue("$what: ${misses.take(WIPE_MISSES_SHOWN)} of ${misses.size}") { misses.size shouldBe 0 }
}

internal fun assertApart(
  expected: Luma,
  wrong: Luma,
  tolerance: Int,
  what: String,
) {
  var widest = 0
  for (y in 0 until expected.height) {
    for (x in 0 until expected.width) widest = maxOf(widest, abs(expected[x, y] - wrong[x, y]))
  }
  withClue("$what: the nearest wrong reading must miss by more than twice the tolerance, it misses by $widest") {
    (widest > 2 * tolerance).shouldBeTrue()
  }
}

internal fun assertNear(
  read: Triple<Int, Int, Int>,
  expected: Triple<Int, Int, Int>,
  what: String,
  tolerance: Int,
) {
  withClue("$what read $read against $expected") { (widest(read, expected) <= tolerance).shouldBeTrue() }
}

internal fun widest(
  one: Triple<Int, Int, Int>,
  other: Triple<Int, Int, Int>,
): Int = maxOf(abs(one.first - other.first), abs(one.second - other.second), abs(one.third - other.third))

internal sealed interface WipeSide {
  fun lumaOf(
    slot: Long,
    read: (Long) -> Luma,
  ): Luma

  class Plain(
    internal val shift: Long,
  ) : WipeSide {
    override fun lumaOf(
      slot: Long,
      read: (Long) -> Luma,
    ): Luma = read(slot + shift)
  }

  class Colour(
    internal val colour: ArgbColor,
  ) : WipeSide {
    override fun lumaOf(
      slot: Long,
      read: (Long) -> Luma,
    ): Luma {
      val code = greyOf(colour.red, colour.green, colour.blue)
      return Luma(WIPE_SIZE.width, WIPE_SIZE.height) { _, _ -> code }
    }
  }
}

internal class Luma(
  val width: Int,
  val height: Int,
  codeAt: (Int, Int) -> Int,
) {
  internal val codes = IntArray(width * height) { codeAt(it % width, it / width) }

  operator fun get(
    x: Int,
    y: Int,
  ): Int = codes[y * width + x]

  fun sample(
    x: Int,
    y: Int,
  ): Int = if (x in 0 until width && y in 0 until height) get(x, y) else WIPE_GAP

  fun lineMean(
    from: TransitionEdge,
    line: Int,
  ): Int {
    val across = from == TransitionEdge.Start || from == TransitionEdge.End
    val length = if (across) height else width
    val sum = (0 until length).sumOf { if (across) get(line, it) else get(it, line) }
    return (sum + length / 2) / length
  }
}

internal class WipeRead(
  internal val path: String,
  internal val times: List<Duration>,
) {
  fun probe(slot: Long): FrameProbe =
    frameOf(AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null), null, times[slot.toInt()], true)
}

internal fun AvComposition.lumaAt(at: Duration): Luma =
  frameOf(composition, videoComposition, at, inFileCodes = true).luma()

internal fun FrameProbe.luma(): Luma =
  Luma(width, height) { x, y ->
    val (red, green, blue) = at((x + WIPE_HALF_PIXEL) / width, (y + WIPE_HALF_PIXEL) / height)
    greyOf(red, green, blue)
  }

internal fun greyOf(
  red: Int,
  green: Int,
  blue: Int,
): Int = (LUMA_RED * red + LUMA_GREEN * green + LUMA_BLUE * blue + LUMA_HALF) / LUMA_SCALE
