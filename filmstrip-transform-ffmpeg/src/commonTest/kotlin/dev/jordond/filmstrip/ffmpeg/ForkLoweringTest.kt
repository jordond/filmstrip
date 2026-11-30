package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.LiveBranches
import dev.jordond.filmstrip.effect.PlaneLanes
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FilterGraphBuilder
import dev.jordond.filmstrip.ffmpeg.internal.lowering.filterNames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.liveFilterNames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * How a node with a fork is written: the pad is split, the fork runs on one copy and the node reads both.
 */
class ForkLoweringTest {
  private val gain = listOf(FilterNode("colorchannelmixer", "rr" to "0.5"), FilterNode("lutrgb", "r" to "val"))
  private val blend = FilterNode("blend", listOf(FilterArgument("all_mode", "multiply")), gain)

  @Test
  fun `a fork in the middle of a chain splits what ran before it`() {
    val graph = FilterGraphBuilder()
    graph.chain(listOf("in"), listOf(FilterNode("hflip"), blend, FilterNode("vflip")), "out")

    graph.build("out") shouldBe
      "[in]hflip,split=outputs=2[outfork0a][outfork0b];" +
      "[outfork0b]colorchannelmixer=rr=0.5,lutrgb=r=val[outfork0c];" +
      "[outfork0a][outfork0c]blend=all_mode=multiply,vflip[out]"
  }

  @Test
  fun `a fork at the head of a chain splits the pad the chain reads`() {
    val graph = FilterGraphBuilder()
    graph.chain(listOf("in"), listOf(blend), "out")

    graph.build("out") shouldBe
      "[in]split=2[outfork0a][outfork0b];" +
      "[outfork0b]colorchannelmixer=rr=0.5,lutrgb=r=val[outfork0c];" +
      "[outfork0a][outfork0c]blend=all_mode=multiply[out]"
  }

  @Test
  fun `each fork in a chain gets pads of its own`() {
    val graph = FilterGraphBuilder()
    graph.chain(listOf("in"), listOf(blend, blend), "out")

    val text = graph.build("out")

    text shouldContain "[outfork0a][outfork0c]blend=all_mode=multiply,split=outputs=2[outfork1a][outfork1b]"
    text shouldContain "[outfork1a][outfork1c]blend=all_mode=multiply[out]"
  }

  @Test
  fun `a fork runs plane lanes and a fork of its own`() {
    val lanes = PlaneLanes.node(listOf("r", "g", "b"), PlaneLanes.OPAQUE.format)
    val outer = FilterNode("blend", emptyList(), listOf(lanes, blend))
    val graph = FilterGraphBuilder()
    graph.chain(listOf("in"), listOf(outer), "out")

    val text = graph.build("out")

    text shouldContain "[outfork0b]format=pix_fmts=gbrp16le,extractplanes=planes=r+g+b[outfork0clane0r]"
    text shouldContain "setrange=range=limited,split=outputs=2[outfork0cfork1a][outfork0cfork1b]"
    text shouldContain "[outfork0cfork1a][outfork0cfork1c]blend=all_mode=multiply[outfork0c]"
    text shouldContain "[outfork0a][outfork0c]blend[out]"
  }

  @Test
  fun `a fork after plane lanes reads the merged lanes`() {
    val lanes = PlaneLanes.node(listOf("r", "g", "b"), PlaneLanes.OPAQUE.format)
    val graph = FilterGraphBuilder()
    graph.chain(listOf("in"), listOf(lanes, blend), "out")

    graph.build("out") shouldContain "format=gbrpf32le,setrange=range=limited,split=outputs=2[outfork1a][outfork1b]"
  }

  @Test
  fun `a fork on a chain that reads two pads is refused`() {
    assertFailsWith<IllegalArgumentException> {
      FilterGraphBuilder().chain(listOf("a", "b"), listOf(blend), "out")
    }
  }

  @Test
  fun `a forked node is never written as one filter`() {
    assertFailsWith<IllegalArgumentException> { blend.render() }
    assertFailsWith<IllegalArgumentException> { listOf(FilterNode("null"), blend).render() }
  }

  @Test
  fun `a fragment names the filters of its forks and the split that feeds them`() {
    val lanes = PlaneLanes.node(listOf("r", "g", "b"), PlaneLanes.OPAQUE.format)
    val nested = FilterNode("maskedmerge", emptyList(), listOf(lanes, blend))

    FilterFragment(chain = listOf(nested)).filterNames() shouldBe
      setOf("maskedmerge", "format", "extractplanes", "mergeplanes", "blend", "colorchannelmixer", "lutrgb", "split")
    FilterFragment(post = listOf(blend)).filterNames() shouldContainAll listOf("blend", "lutrgb", "split")
    FilterFragment(chain = listOf(FilterNode("null"))).filterNames() shouldBe setOf("null")
  }

  @Test
  fun `a live form names the filters of its forks and the split that feeds them`() {
    val branch = FilterBranch(listOf(FilterBranch.INPUT), listOf(blend), listOf("out"))
    val fragment = FilterFragment(live = LiveBranches(emptyList(), listOf(branch)))

    fragment.liveFilterNames() shouldContainAll listOf("blend", "lutrgb", "split")
  }
}
