package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlaneLanes
import dev.jordond.filmstrip.geometry.Fill

internal fun FilterNode.render(): String {
  require(fork.isEmpty()) { "$name forks the pad it reads, which a single chain of text cannot hold" }
  return if (arguments.isEmpty()) {
    name
  } else {
    name + "=" + arguments.joinToString(":") { "${it.key}=${escapeFilterValue(it.value)}" }
  }
}

internal fun List<FilterNode>.render(): String = joinToString(",") { it.render() }

internal fun fillColor(fill: Fill): String = renderColor(fillArgb(fill).argb)

internal fun fillArgb(fill: Fill): ArgbColor =
  when (val arm = fill) {
    is Fill.Solid -> arm.color
    is Fill.Blurred -> ArgbColor.Black
  }

private fun renderColor(argb: Int): String = "0x" + (argb and 0xFFFFFF).toString(16).padStart(HEX_DIGITS, '0')

internal fun solidColor(argb: Int): String =
  renderColor(argb) + (argb ushr ALPHA_SHIFT).toString(16).padStart(ALPHA_DIGITS, '0')

internal fun transparentColor(): String = "black@0"

private const val HEX_DIGITS = 6
private const val ALPHA_DIGITS = 2
private const val ALPHA_SHIFT = 24

internal class FilterGraphBuilder {
  private val chains = mutableListOf<String>()
  private val produced = mutableSetOf<String>()
  private val consumed = mutableListOf<String>()
  private val sources = linkedMapOf<List<FilterNode>, MutableList<String>>()

  fun source(
    nodes: List<FilterNode>,
    output: String,
  ) {
    require(nodes.isNotEmpty()) { "A source needs at least one filter" }
    require(produced.add(output)) { "Pad [$output] is written twice" }
    sources.getOrPut(nodes) { mutableListOf() } += output
  }

  fun chain(
    inputs: List<String>,
    nodes: List<FilterNode>,
    output: String,
  ) {
    require(nodes.isNotEmpty()) { "A chain needs at least one filter" }
    require(output !in produced) { "Pad [$output] is written twice" }
    var reads = inputs
    val pending = mutableListOf<FilterNode>()
    var expanded = 0
    nodes.forEach { node ->
      if (node.name == PlaneLanes.NAME) {
        val target = laneTarget(node)
        reads = planeLanes(reads, pending, target, "$output$LANE_PAD${expanded++}")
        pending.clear()
        pending += target.merge
        pending += FilterNode("setrange", "range" to "limited")
      } else if (node.fork.isNotEmpty()) {
        reads = forked(reads, pending, node.fork, "$output$FORK_PAD${expanded++}")
        pending.clear()
        pending += FilterNode(node.name, node.arguments)
      } else {
        pending += node
      }
    }
    write(reads, pending, listOf(output))
  }

  private fun forked(
    reads: List<String>,
    pending: List<FilterNode>,
    fork: List<FilterNode>,
    prefix: String,
  ): List<String> {
    require(pending.isNotEmpty() || reads.size == 1) { "A forked node reads one pad, not $reads" }
    val frame = "${prefix}a"
    val copy = "${prefix}b"
    val worked = "${prefix}c"
    if (pending.isEmpty()) {
      split(reads.single(), listOf(frame, copy))
    } else {
      write(reads, pending + FilterNode("split", "outputs" to "2"), listOf(frame, copy))
    }
    chain(listOf(copy), fork, worked)
    return listOf(frame, worked)
  }

  private fun planeLanes(
    reads: List<String>,
    pending: List<FilterNode>,
    target: LaneTarget,
    prefix: String,
  ): List<String> {
    require(pending.isNotEmpty() || reads.size == 1) { "A plane lanes node reads one pad, not $reads" }
    val pin = FilterNode("format", "pix_fmts" to target.pin)
    val extract = FilterNode("extractplanes", "planes" to target.extracted.joinToString("+"))
    write(reads, pending + pin + extract, target.extracted.map { "$prefix$it" })
    return target.slots.map { plane ->
      "$prefix$plane$FLOAT_PAD".also {
        write(listOf("$prefix$plane"), listOf(FilterNode("format", "pix_fmts" to target.lane)), listOf(it))
      }
    }
  }

  private fun laneTarget(node: FilterNode): LaneTarget {
    val arguments = node.arguments.associate { it.key to it.value }
    val planes = requireNotNull(arguments[PlaneLanes.PLANES]) { "A plane lanes node names no planes" }.split("+")
    val format = requireNotNull(arguments[PlaneLanes.FORMAT]) { "A plane lanes node names no format" }
    val target =
      requireNotNull(PlaneLanes.target(format)) {
        "A plane lanes node targets $format, expected one of ${PlaneLanes.TARGETS}"
      }
    val family =
      requireNotNull(PLANE_FAMILIES.firstOrNull { it.slots.containsAll(planes) }) { "$planes mixes Y'CbCr and RGB" }
    val slots = family.slots.take(target.slots.size)
    require(planes.size == slots.size && planes.toSet() == slots.toSet()) {
      "$format holds the planes $slots, the node names $planes"
    }
    val pin = if (target.hasAlpha) family.withAlpha else family.opaque
    return LaneTarget(slots, planes.sortedBy(EXTRACTED_ORDER::indexOf), family.lane, pin, format)
  }

  private fun write(
    inputs: List<String>,
    nodes: List<FilterNode>,
    outputs: List<String>,
  ) {
    outputs.forEach { output -> require(produced.add(output)) { "Pad [$output] is written twice" } }
    consumed += inputs
    chains += inputs.joinToString("") { "[$it]" } + nodes.render() + outputs.joinToString("") { "[$it]" }
  }

  fun split(
    input: String,
    outputs: List<String>,
  ): Unit = fanOut("split", input, outputs)

  fun asplit(
    input: String,
    outputs: List<String>,
  ): Unit = fanOut("asplit", input, outputs)

  private fun fanOut(
    filter: String,
    input: String,
    outputs: List<String>,
  ) {
    require(outputs.size >= 2) { "A split needs at least two outputs" }
    outputs.forEach { output -> require(produced.add(output)) { "Pad [$output] is written twice" } }
    consumed += input
    chains += "[$input]$filter=${outputs.size}" + outputs.joinToString("") { "[$it]" }
  }

  fun build(vararg terminals: String): String {
    sources.forEach { (nodes, outputs) ->
      val fanned = if (outputs.size > 1) ",split=${outputs.size}" else ""
      chains += nodes.render() + fanned + outputs.joinToString("") { "[$it]" }
    }
    val readTwice =
      consumed
        .groupingBy { it }
        .eachCount()
        .filterValues { it > 1 }
        .keys
    require(readTwice.isEmpty()) { "Pads read more than once: $readTwice" }
    val dangling = produced - consumed.toSet() - terminals.toSet()
    require(dangling.isEmpty()) { "Pads written but never read: $dangling" }
    return chains.joinToString(";")
  }
}

private class LaneTarget(
  val slots: List<String>,
  val extracted: List<String>,
  val lane: String,
  val pin: String,
  format: String,
) {
  val merge =
    FilterNode(
      "mergeplanes",
      *(slots.indices.flatMap { listOf("map${it}s" to "$it", "map${it}p" to "0") } + ("format" to format))
        .toTypedArray(),
    )
}

private class PlaneFamily(
  val slots: List<String>,
  val lane: String,
  val opaque: String,
  val withAlpha: String,
)

private const val GRAY_FLOAT = "grayf32le"

private val PLANE_FAMILIES =
  listOf(
    PlaneFamily(PlaneLanes.YCBCR_SLOTS, GRAY_FLOAT, "yuv444p16le", "yuva444p16le"),
    PlaneFamily(PlaneLanes.RGB_SLOTS, GRAY_FLOAT, "gbrp16le", "gbrap16le"),
  )

private val EXTRACTED_ORDER = listOf("y", "u", "v", "r", "g", "b", "a")

private const val LANE_PAD = "lane"
private const val FORK_PAD = "fork"
private const val FLOAT_PAD = "f"
