package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.math.abs

internal const val FFMPEG_420_CHROMA_FRINGE_PX = 1

internal enum class RampFixture(
  private val planes: String,
) {
  Rows("lum=40+150*Y/H:cb=96+64*X/W:cr=160-64*Y/H"),
  Columns("lum=220-150*X/W:cb=160-64*Y/H:cr=96+64*X/W"),
  ;

  fun write(
    size: Size,
    rate: Int,
  ): File {
    val target = File.createTempFile("filmstrip-ramp", ".mkv").also { it.deleteOnExit() }
    val picture = "color=c=black:s=${size.width}x${size.height}:r=$rate:d=1,format=yuv420p,geq=$planes"
    val tags = listOf("-color_primaries", "bt709", "-color_trc", "bt709", "-colorspace", "bt709", "-color_range", "tv")
    val command =
      listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", picture) + tags +
        listOf("-c:v", "ffv1", "-pix_fmt", "yuv420p", target.absolutePath)
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    val log = process.inputStream.readAllBytes().decodeToString()
    withClue("ffmpeg could not write the ramp clip: $log") { process.waitFor() shouldBe 0 }
    return target
  }
}

internal class WipeSlots(
  val even: Long,
  val odd: Long,
  val third: Long,
)

internal fun edgeAt(
  window: ResolvedTransition,
  slot: Long,
  extent: Int,
): Int = wipeEdgePx(transitionProgressAt(slot, window.slots, window.easing), extent)

internal fun wipeSlotsOf(
  window: ResolvedTransition,
  extent: Int,
): WipeSlots {
  val middle = (window.slots.first + window.slots.last) / 2
  val nearest = window.slots.sortedBy { abs(it - middle) }.filter { edgeAt(window, it, extent) in 1 until extent }
  val even = nearest.first { edgeAt(window, it, extent) % 2 == 0 }
  val odd = nearest.first { edgeAt(window, it, extent) % 2 == 1 }
  val aimed = window.slots.first + (window.slots.last - window.slots.first + 1) / 3
  val third = window.slots.filter { it != even && it != odd }.minBy { abs(it - aimed) }
  return WipeSlots(even, odd, third)
}

internal fun TransitionEdge.extentIn(size: Size): Int =
  if (this == TransitionEdge.Start || this == TransitionEdge.End) size.width else size.height

internal fun TransitionEdge.revealsAt(
  x: Int,
  y: Int,
  edge: Int,
  size: Size,
): Boolean =
  when (this) {
    TransitionEdge.Start -> x < edge
    TransitionEdge.End -> x >= size.width - edge
    TransitionEdge.Top -> y < edge
    TransitionEdge.Bottom -> y >= size.height - edge
  }

internal fun assertWipeFrame(
  read: Yuv420Frame,
  earlier: Yuv420Frame,
  later: Yuv420Frame,
  from: TransitionEdge,
  edge: Int,
  tolerance: Int,
  what: String,
) {
  val size = Size(read.width, read.height)
  val mismatches = mutableListOf<String>()
  var separated = 0
  for (y in 0 until size.height) {
    for (x in 0 until size.width) {
      val revealed = from.revealsAt(x, y, edge, size)
      val expected = if (revealed) later.luma(x, y) else earlier.luma(x, y)
      if (abs(later.luma(x, y) - earlier.luma(x, y)) > 2 * tolerance) separated++
      if (abs(read.luma(x, y) - expected) >
        tolerance
      ) {
        mismatches += "luma ($x,$y) read ${read.luma(x, y)} not $expected"
      }
    }
  }
  withClue("$what: the two sides must differ by more than twice the tolerance over most of the frame") {
    (separated * 2 > size.width * size.height) shouldBe true
  }
  withClue("$what from $from at edge $edge: ${mismatches.take(MISMATCHES_SHOWN)} of ${mismatches.size}") {
    mismatches.size shouldBe 0
  }
  assertChroma(read, earlier, later, from, edge, tolerance, what)
}

private fun assertChroma(
  read: Yuv420Frame,
  earlier: Yuv420Frame,
  later: Yuv420Frame,
  from: TransitionEdge,
  edge: Int,
  tolerance: Int,
  what: String,
) {
  val size = Size(read.width, read.height)
  val mismatches = mutableListOf<String>()
  val straddling = mutableSetOf<Int>()
  for (row in 0 until size.height / 2) {
    for (column in 0 until size.width / 2) {
      val sides =
        (0..1).flatMap { dy ->
          (0..1).map { dx -> from.revealsAt(2 * column + dx, 2 * row + dy, edge, size) }
        }
      val readCodes = intArrayOf(read.cb(column, row), read.cr(column, row))
      val laterCodes = intArrayOf(later.cb(column, row), later.cr(column, row))
      val earlierCodes = intArrayOf(earlier.cb(column, row), earlier.cr(column, row))
      val straddles = sides.toSet().size > 1
      if (straddles) straddling += if (from.isHorizontal()) column else row
      val accepted =
        when {
          straddles -> listOf(laterCodes, earlierCodes)
          sides.first() -> listOf(laterCodes)
          else -> listOf(earlierCodes)
        }
      val fits = accepted.any { codes -> codes.indices.all { abs(readCodes[it] - codes[it]) <= tolerance } }
      if (!fits) mismatches += "chroma ($column,$row) read ${readCodes.toList()}"
    }
  }
  withClue("$what from $from at edge $edge: ${mismatches.take(MISMATCHES_SHOWN)} of ${mismatches.size}") {
    mismatches.size shouldBe 0
  }
  withClue("$what: an odd threshold splits one chroma sample line and an even one splits none") {
    straddling.size shouldBe (threshold(from, edge, size) % 2)
    straddling.size shouldBeLessThanOrEqual FFMPEG_420_CHROMA_FRINGE_PX
  }
}

private fun TransitionEdge.isHorizontal(): Boolean = this == TransitionEdge.Start || this == TransitionEdge.End

private fun threshold(
  from: TransitionEdge,
  edge: Int,
  size: Size,
): Int =
  when (from) {
    TransitionEdge.Start, TransitionEdge.Top -> edge
    TransitionEdge.End -> size.width - edge
    TransitionEdge.Bottom -> size.height - edge
  }

internal fun assertFramesNear(
  read: Yuv420Frame,
  expected: Yuv420Frame,
  tolerance: Int,
  what: String,
) {
  var worst = 0
  for (y in 0 until read.height) {
    for (x in 0 until read.width) {
      worst =
        maxOf(worst, abs(read.luma(x, y) - expected.luma(x, y)))
    }
  }
  for (row in 0 until read.height / 2) {
    for (column in 0 until read.width / 2) {
      worst = maxOf(worst, abs(read.cb(column, row) - expected.cb(column, row)))
      worst = maxOf(worst, abs(read.cr(column, row) - expected.cr(column, row)))
    }
  }
  withClue("$what differs by $worst codes") { worst shouldBeLessThanOrEqual tolerance }
}

private const val MISMATCHES_SHOWN = 5
