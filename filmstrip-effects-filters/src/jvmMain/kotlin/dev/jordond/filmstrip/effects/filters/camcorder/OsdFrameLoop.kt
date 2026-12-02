package dev.jordond.filmstrip.effects.filters.camcorder

import dev.jordond.filmstrip.geometry.Size
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class OsdFrameLoop(
  val from: Duration,
  val until: Duration,
  val region: PixelRect,
  val animation: ByteArray,
)

internal fun osdFrameLoops(
  osd: CamcorderOsd,
  frame: Size,
  from: Duration,
  until: Duration,
): List<OsdFrameLoop> {
  val counters = osd.frameCountLines
  if (counters.isEmpty()) return emptyList()
  val base = wholeSecondOf(from)
  val checked = osd.changesWithin(base, maxOf(until, base + ONE_SECOND), withFrames = false)
  val restChanges = checked.map { it.at.inWholeMicroseconds % MICROS_PER_SECOND }.distinct()
  val bounds = checked.map { countBounds(osd, it.state, frame, counters) }
  val firsts = checked.indices.filter { it == 0 || bounds[it] != bounds[it - 1] }
  return firsts.mapIndexedNotNull { order, index ->
    val start = if (index == 0) base else checked[index].at
    val end = firsts.getOrNull(order + 1)?.let { minOf(checked[it].at, until) } ?: until
    val drawn = bounds[index].values.filterNot { it.isEmpty }
    if (start >= end || drawn.isEmpty()) return@mapIndexedNotNull null
    val region = drawn.reduce(PixelRect::union)
    OsdFrameLoop(start, end, region, loopAnimation(osd, frame, region, checked[index].state, restChanges))
  }
}

private fun countBounds(
  osd: CamcorderOsd,
  state: OsdState,
  frame: Size,
  counters: List<Int>,
): Map<Int, PixelRect> =
  counters.associateWith { line ->
    val length = state.lines[line].runs.sumOf { it.text.length }
    osd.charBounds(state, frame.width, frame.height, line, length - frameDigits(osd.rate) until length)
  }

private fun loopAnimation(
  osd: CamcorderOsd,
  frame: Size,
  region: PixelRect,
  layout: OsdState,
  restChanges: List<Long>,
): ByteArray {
  val counters = osd.frameCountLines
  val starts = listOf(0L) + frameStartsWithinSecond(osd.rate)
  val counts =
    counters.flatMap { line ->
      val offset = (osd.spec.elements[line] as OsdElement.Counter).start.inWholeMicroseconds
      starts.map { start -> ceilToClock(Math.floorMod(start - offset, MICROS_PER_SECOND)) % MICROS_PER_SECOND }
    }
  val times = (listOf(0L) + counts + restChanges).distinct().sorted()
  val writer = ApngWriter(Size(region.width, region.height), times.size)
  val whole = PixelRect(0, 0, region.width, region.height)
  times.forEachIndexed { index, at ->
    val next = times.getOrNull(index + 1) ?: MICROS_PER_SECOND
    val state = framesOnly(countsOf(layout, osd.stateAt(at.microseconds), counters), counters)
    val raster = osd.rasterOf(state, frame.width, frame.height, region)
    writer.frame(whole, raster.rgbaBytes(), Delay(((next - at) / OsdParams.STATE_CLOCK_MICROS).toInt(), TICKS))
  }
  return writer.finish()
}

private fun countsOf(
  layout: OsdState,
  shown: OsdState,
  counters: List<Int>,
): OsdState =
  OsdState(
    layout.lines.mapIndexed { index, line ->
      if (index in counters) line.copy(runs = line.runs.dropLast(1) + shown.lines[index].runs.last()) else line
    },
  )

private fun ceilToClock(micros: Long): Long =
  (micros + OsdParams.STATE_CLOCK_MICROS - 1) / OsdParams.STATE_CLOCK_MICROS * OsdParams.STATE_CLOCK_MICROS

internal fun wholeSecondOf(time: Duration): Duration =
  (time.inWholeMicroseconds.coerceAtLeast(0) / MICROS_PER_SECOND * MICROS_PER_SECOND).microseconds

private val ONE_SECOND = MICROS_PER_SECOND.microseconds
private const val TICKS = TICKS_PER_SECOND.toInt()
