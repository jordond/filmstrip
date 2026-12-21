package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.LiveInput
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal const val LIVE_PROTOCOL: String = "unix"

internal const val LIVE_PIXEL_FORMAT: String = "yuv420p"

internal const val MAX_LIVE_INPUTS: Int = 16

internal fun tooManyLiveInputs(count: Int): String? =
  if (count > MAX_LIVE_INPUTS) {
    "This plan reads $count live inputs and a graph opens at most $MAX_LIVE_INPUTS, so its looks draw their maps " +
      "with their own graphs."
  } else {
    null
  }

internal fun noLiveProtocol(): String =
  "This ffmpeg build has no $LIVE_PROTOCOL input protocol, so a look draws its map with its own graph."

internal fun FilterFragment.liveFilterNames(): Set<String> =
  buildSet {
    val form = live ?: return@buildSet
    addAll(LIVE_INPUT_FILTERS)
    form.branches.flatMap { it.nodes }.forEach { addAll(it.filters()) }
    if (form.branches.any { it.writes.size > 1 }) add("split")
  }

private val LIVE_INPUT_FILTERS = setOf("setparams", "format", "settb", "setpts")

internal fun InputSpec.liveArguments(): List<String> {
  val input = (source as? InputSource.Live)?.input ?: return emptyList()
  return listOf(
    "-f",
    "rawvideo",
    "-pixel_format",
    LIVE_PIXEL_FORMAT,
    "-video_size",
    "${input.width}x${input.height}",
    "-framerate",
    input.ticksPerSecond.toString(),
  )
}

internal fun liveInputNodes(
  input: LiveInput,
  index: Int,
): List<FilterNode> =
  listOf(
    FilterNode("setparams", "range" to "tv", "colorspace" to "bt709"),
    FilterNode("format", "pix_fmts" to LIVE_GRAPH_FORMAT),
    FilterNode("settb", "expr" to "1/$LIVE_STAMP_BASE"),
    FilterNode("setpts", "expr" to input.tickOpening("N+${liveStartHolder(index)}")),
  )

internal fun InputSource.Live.startTick(windowOpensAt: Duration): Int {
  val opens = (origin + windowOpensAt).toDouble(DurationUnit.SECONDS)
  return (floor(opens * input.ticksPerSecond).toInt() - ceil(input.ticksPerSecond).toInt()).coerceAtLeast(0)
}

internal fun String.withLiveStarts(
  inputs: List<InputSpec>,
  windowOpensAt: Duration,
): String =
  inputs.foldIndexed(this) { index, graph, input ->
    val live = input.source as? InputSource.Live
    if (live == null) graph else graph.replace(liveStartHolder(index), live.startTick(windowOpensAt).toString())
  }

private fun liveStartHolder(index: Int) = "<live-start-$index>"

private const val LIVE_GRAPH_FORMAT = "yuva420p"

internal const val LIVE_STAMP_BASE: Int = 1_000_000
