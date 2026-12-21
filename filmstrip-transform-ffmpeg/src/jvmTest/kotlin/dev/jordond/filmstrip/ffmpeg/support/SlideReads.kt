package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal interface Planes {
  val size: Size

  fun luma(
    x: Int,
    y: Int,
  ): Int

  fun cb(
    column: Int,
    row: Int,
  ): Int

  fun cr(
    column: Int,
    row: Int,
  ): Int
}

internal fun Yuv420Frame.planes(): Planes {
  val frame = this
  return object : Planes {
    override val size = Size(frame.width, frame.height)

    override fun luma(
      x: Int,
      y: Int,
    ) = frame.luma(x, y)

    override fun cb(
      column: Int,
      row: Int,
    ) = frame.cb(column, row)

    override fun cr(
      column: Int,
      row: Int,
    ) = frame.cr(column, row)
  }
}

internal class TenBitFrame(
  override val size: Size,
  bytes: ByteArray,
) : Planes {
  private val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
  private val lumaSamples = size.width * size.height
  private val chromaSamples = lumaSamples / 4

  private fun at(offset: Int): Int = samples.get(offset).toInt() and TEN_BIT_MASK

  override fun luma(
    x: Int,
    y: Int,
  ): Int = at(y * size.width + x)

  override fun cb(
    column: Int,
    row: Int,
  ): Int = at(lumaSamples + row * (size.width / 2) + column)

  override fun cr(
    column: Int,
    row: Int,
  ): Int = at(lumaSamples + chromaSamples + row * (size.width / 2) + column)
}

internal enum class CombFixture(
  private val luma: String,
  private val cb: String,
  private val cr: String,
) {
  Forward("mod(X*7+Y*13,200)+20", "mod(X*11+Y*5,150)+50", "mod(X*3+Y*17,150)+60"),
  Across("mod(X*11+Y*3,180)+30", "mod(X*5+Y*7,140)+40", "mod(X*13+Y*2,140)+70"),
  ;

  fun write(
    size: Size,
    rate: Int,
  ): File {
    val planes = "lum='$luma':cb='$cb':cr='$cr'"
    val tags = listOf("-color_primaries", "bt709", "-color_trc", "bt709", "-colorspace", "bt709", "-color_range", "tv")
    return combClip(size, rate, "format=yuv420p,geq=$planes", tags, "yuv420p")
  }

  fun writeHdr(
    size: Size,
    rate: Int,
    transfer: HdrTransfer,
  ): File {
    val planes = "lum='($luma)*4':cb='($cb)*4':cr='($cr)*4'"
    val trc = if (transfer == HdrTransfer.Pq) "smpte2084" else "arib-std-b67"
    val grade = "setparams=range=tv:color_primaries=bt2020:color_trc=$trc:colorspace=bt2020nc"
    val tags = listOf("-color_primaries", "bt2020", "-color_trc", trc, "-colorspace", "bt2020nc", "-color_range", "tv")
    return combClip(size, rate, "format=$TEN_BIT_FORMAT,geq=$planes,$grade", tags, TEN_BIT_FORMAT)
  }

  private fun combClip(
    size: Size,
    rate: Int,
    filters: String,
    tags: List<String>,
    format: String,
  ): File {
    val target = File.createTempFile("filmstrip-comb", ".mkv").also { it.deleteOnExit() }
    val picture = "color=c=black:s=${size.width}x${size.height}:r=$rate:d=1,$filters"
    val command =
      listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", picture) + tags +
        listOf("-c:v", "ffv1", "-pix_fmt", format, target.absolutePath)
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    val log = process.inputStream.readAllBytes().decodeToString()
    withClue("ffmpeg could not write the comb clip: $log") { process.waitFor() shouldBe 0 }
    return target
  }
}

internal enum class Move {
  Slide,
  Push,
}

internal class MoveSlots(
  val even: Long,
  val odd: Long,
  val third: Long,
)

internal fun offsetAt(
  window: ResolvedTransition,
  slot: Long,
  extent: Int,
): Int = slideOffsetPx(transitionProgressAt(slot, window.slots, window.easing), extent)

internal fun moveSlotsOf(
  window: ResolvedTransition,
  extent: Int,
): MoveSlots {
  val middle = (window.slots.first + window.slots.last) / 2
  val nearest = window.slots.sortedBy { abs(it - middle) }.filter { offsetAt(window, it, extent) in 1 until extent }
  val even = nearest.first { offsetAt(window, it, extent) % 2 == 0 }
  val odd = nearest.first { offsetAt(window, it, extent) % 2 == 1 }
  val aimed = window.slots.first + (window.slots.last - window.slots.first + 1) / 3
  val third = window.slots.filter { it != even && it != odd }.minBy { abs(it - aimed) }
  return MoveSlots(even, odd, third)
}

internal class Pick(
  val later: Boolean,
  val x: Int,
  val y: Int,
)

internal fun pickOf(
  move: Move,
  from: TransitionEdge,
  x: Int,
  y: Int,
  offset: Int,
  size: Size,
): Pick {
  val push = move == Move.Push
  return when (from) {
    TransitionEdge.Start -> {
      if (x < offset) Pick(true, x + size.width - offset, y) else Pick(false, if (push) x - offset else x, y)
    }
    TransitionEdge.End -> {
      if (x >= size.width - offset) {
        Pick(true, x - size.width + offset, y)
      } else {
        Pick(false, if (push) x + offset else x, y)
      }
    }
    TransitionEdge.Top -> {
      if (y < offset) Pick(true, x, y + size.height - offset) else Pick(false, x, if (push) y - offset else y)
    }
    TransitionEdge.Bottom -> {
      if (y >= size.height - offset) {
        Pick(true, x, y - size.height + offset)
      } else {
        Pick(false, x, if (push) y + offset else y)
      }
    }
  }
}

internal fun assertMovedFrame(
  read: Planes,
  earlier: Planes,
  later: Planes,
  move: Move,
  from: TransitionEdge,
  offset: Int,
  what: String,
) {
  val size = read.size
  val mismatches = mutableListOf<String>()
  for (y in 0 until size.height) {
    for (x in 0 until size.width) {
      val pick = pickOf(move, from, x, y, offset, size)
      val expected = (if (pick.later) later else earlier).luma(pick.x, pick.y)
      if (read.luma(x, y) != expected) mismatches += "luma ($x,$y) read ${read.luma(x, y)} not $expected"
    }
  }
  withClue("$what: $move from $from at $offset: ${mismatches.take(MISMATCHES_SHOWN)} of ${mismatches.size}") {
    mismatches.size shouldBe 0
  }
  assertMovedChroma(read, earlier, later, move, from, offset, what)
}

private fun assertMovedChroma(
  read: Planes,
  earlier: Planes,
  later: Planes,
  move: Move,
  from: TransitionEdge,
  offset: Int,
  what: String,
) {
  val size = read.size
  val mismatches = mutableListOf<String>()
  val straddling = mutableSetOf<Int>()
  for (row in 0 until size.height / 2) {
    for (column in 0 until size.width / 2) {
      val picks =
        (0..1).flatMap { dy -> (0..1).map { dx -> pickOf(move, from, 2 * column + dx, 2 * row + dy, offset, size) } }
      if (picks.map { it.later }.toSet().size > 1) straddling += if (from.isHorizontal()) column else row
      val accepted =
        picks.map { pick ->
          val source = if (pick.later) later else earlier
          source.cb(pick.x / 2, pick.y / 2) to source.cr(pick.x / 2, pick.y / 2)
        }
      val codes = read.cb(column, row) to read.cr(column, row)
      if (codes !in accepted) mismatches += "chroma ($column,$row) read $codes"
    }
  }
  withClue("$what: $move from $from at $offset: ${mismatches.take(MISMATCHES_SHOWN)} of ${mismatches.size}") {
    mismatches.size shouldBe 0
  }
  withClue("$what: an odd offset splits one chroma sample line at the seam and an even one splits none") {
    straddling.size shouldBe offset % 2
    straddling.size shouldBeLessThanOrEqual FFMPEG_420_CHROMA_FRINGE_PX
  }
}

private fun TransitionEdge.isHorizontal(): Boolean = this == TransitionEdge.Start || this == TransitionEdge.End

internal fun assertSamePlanes(
  read: Planes,
  expected: Planes,
  what: String,
) {
  var differing = 0
  for (y in 0 until read.size.height) {
    for (x in 0 until read.size.width) {
      if (read.luma(x, y) != expected.luma(x, y)) differing++
    }
  }
  for (row in 0 until read.size.height / 2) {
    for (column in 0 until read.size.width / 2) {
      if (read.cb(column, row) != expected.cb(column, row)) differing++
      if (read.cr(column, row) != expected.cr(column, row)) differing++
    }
  }
  withClue("$what differs in $differing samples") { differing shouldBe 0 }
}

private const val MISMATCHES_SHOWN = 5
private const val TEN_BIT_MASK = 0xFFFF
