package dev.jordond.filmstrip.ffmpeg.internal.probe

import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal fun syncNeighboursArguments(
  toolchain: Toolchain,
  path: String,
  from: Duration,
  to: Duration,
): List<String> =
  listOf(
    toolchain.ffprobe,
    "-v",
    "error",
    "-select_streams",
    "v:0",
    "-show_entries",
    "packet=pts_time,flags",
    "-of",
    "csv=p=0",
    "-read_intervals",
    "${from.printedSeconds}%${to.printedSeconds}",
    path,
  )

internal fun parseKeyPackets(output: String): List<Duration> =
  output
    .lineSequence()
    .mapNotNull { parseCopyPacket(it) }
    .filter { it.key && it.pts.isFinite() }
    .map { it.pts }
    .toList()

internal fun neighboursAmong(
  keys: Collection<Duration>,
  ask: KeyAsk,
): SyncNeighbours =
  SyncNeighbours(
    before = keys.filter { it >= ask.from && it <= ask.at }.maxOrNull(),
    after = keys.filter { it > ask.at && it <= ask.to }.minOrNull(),
  )

private val Duration.printedSeconds: String get() = formatSeconds(toDouble(DurationUnit.SECONDS))

internal class KeyWindows {
  private val keys = mutableSetOf<Duration>()
  private var read = listOf<ClosedRange<Duration>>()

  fun covers(ask: KeyAsk): Boolean = read.any { ask.from >= it.start && ask.to <= it.endInclusive }

  fun add(
    window: ClosedRange<Duration>,
    found: List<Duration>,
  ) {
    keys += found
    val (touching, apart) = read.partition { it.start <= window.endInclusive && window.start <= it.endInclusive }
    val merged =
      touching.fold(window) { all, next ->
        minOf(all.start, next.start)..maxOf(all.endInclusive, next.endInclusive)
      }
    read = (apart + listOf(merged)).sortedBy { it.start }
  }

  val windowCount: Int get() = read.size

  fun neighbours(ask: KeyAsk): SyncNeighbours = neighboursAmong(keys, ask)
}
