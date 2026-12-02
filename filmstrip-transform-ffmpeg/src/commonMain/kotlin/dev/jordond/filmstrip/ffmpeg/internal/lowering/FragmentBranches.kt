package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.LiveInput
import dev.jordond.filmstrip.effect.PlaneLanes
import dev.jordond.filmstrip.effect.WINDOW_CLOCK
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal fun FilterFragment.filterNames(): Set<String> =
  buildSet {
    val nodes =
      chain + listOfNotNull(merge) + post + branches.flatMap { it.nodes } + auxInputs.flatMap { it.chain }
    addAll(nodes.flatMap { it.filters() })
    if (branches.any { it.writes.size > 1 }) add("split")
    if (laysBranches) add(if (readsCompositionClock) "setpts" else "null")
    if (crop != null) addAll(CROPPED_FILTERS)
  }

internal val FilterFragment.laysBranches: Boolean
  get() = branches.isNotEmpty() || (readsCompositionClock && merge == null && crop == null)

internal fun FilterNode.filters(): Set<String> =
  buildSet {
    if (name == PlaneLanes.NAME) addAll(PLANE_LANES_FILTERS) else add(name.substringBefore('@'))
    if (fork.isNotEmpty()) add("split")
    fork.forEach { addAll(it.filters()) }
  }

private const val CHAIN_PAD = "chain"
private val PLANE_LANES_FILTERS = setOf("format", "extractplanes", "mergeplanes")
private val CROPPED_FILTERS = setOf("split", "crop", "overlay")

internal fun FilterGraphBuilder.branches(
  read: String,
  fragment: FilterFragment,
  output: String,
  origin: Duration,
  liveChain: ((input: LiveInput, origin: Duration, output: String) -> Unit)? = null,
) {
  val clock = "round((${formatSeconds(origin.toDouble(DurationUnit.SECONDS))}+$WINDOW_CLOCK)/TB)"
  val input =
    if (fragment.readsCompositionClock) {
      "${output}clock".also { chain(listOf(read), listOf(FilterNode("setpts", "expr" to "PTS+$clock")), it) }
    } else {
      read
    }
  val pad = { name: String -> if (name == FilterBranch.INPUT) input else "$output$name" }
  val live = fragment.live?.takeIf { liveChain != null }
  live?.inputs?.forEach { checkNotNull(liveChain)(it, origin, pad(it.pad)) }
  val laid =
    live?.branches ?: fragment.branches.ifEmpty {
      listOf(FilterBranch(listOf(FilterBranch.INPUT), fragment.chain + fragment.post, listOf(CHAIN_PAD)))
    }
  laid.forEach { branch ->
    if (branch.writes.size > 1) {
      split(pad(branch.reads.single()), branch.writes.map(pad))
    } else if (branch.reads.isEmpty()) {
      source(branch.nodes, pad(branch.writes.single()))
    } else {
      chain(branch.reads.map(pad), branch.nodes, pad(branch.writes.single()))
    }
  }
  val tail =
    if (fragment.readsCompositionClock) FilterNode("setpts", "expr" to "PTS-$clock") else FilterNode("null")
  chain(
    listOf(
      pad(
        laid
          .last()
          .writes
          .single(),
      ),
    ),
    listOf(tail),
    output,
  )
}
