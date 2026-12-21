package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.LiveBranches
import dev.jordond.filmstrip.effect.LiveInput
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.overlay.FrameRun
import dev.jordond.filmstrip.effects.overlay.FrameRuns
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegPlanner
import dev.jordond.filmstrip.ffmpeg.internal.lowering.GraphLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LIVE_PROTOCOL
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MAX_LIVE_INPUTS
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MixSide
import dev.jordond.filmstrip.ffmpeg.internal.lowering.dissolveNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.escapeFilterValue
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.internal.lowering.tooManyLiveInputs
import dev.jordond.filmstrip.ffmpeg.internal.lowering.transitionMixNode
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class GraphTransitionLoweringTest : TransitionLoweringCase() {
  @Test
  fun `each colour edge reads a colour input of the authored colour`() {
    val invocation = invocationOf(gridCompositionFor(fadeThroughTrack()))

    val colours = invocation.inputs.filter { it.source.isColour() }
    colours shouldHaveSize 2
    colours.forEach { input ->
      input.source.shouldBeInstanceOf<InputSource.Generated>().description shouldContain "color=c=0xff7f50ff:"
    }
  }

  @Test
  fun `each colour edge is one blend of the frame then the colour with the shared node`() {
    val track = fadeThroughTrack()
    val invocation = invocationOf(gridCompositionFor(track))
    val first = invocation.inputs.indexOfFirst { it.source.isColour() }
    val out = track.clips[0].transitionOut!!
    val into = track.clips[1].transitionIn!!

    val graph = invocation.filterGraph

    graph shouldContain
      "[${first + 1}:v]" + transitionMixNode(into, rate, MixSide.Later, frame).render() + "[vmix${first + 1}]"
    graph shouldContain "[$first:v]" + transitionMixNode(out, rate, MixSide.Earlier, frame).render() + "[vmix$first]"
  }

  @Test
  fun `a mix sits after the effects under the fill and before the ones over it`() {
    val under = compositionEffect()
    val over = fragmentEffect(FilterFragment(chain = listOf(FilterNode("vignette"))))
    val composition = gridCompositionFor(fadeThroughTrack()).withEffects(listOf(under, over))

    val graph = invocationOf(composition).filterGraph

    val underAt = graph.indexOf("eq=brightness=0.1")
    val mixAt = graph.indexOf("blend=")
    val overAt = graph.indexOf("vignette")
    underAt shouldBeGreaterThan -1
    mixAt shouldBeGreaterThan underAt
    overAt shouldBeGreaterThan mixAt
  }

  @Test
  fun `a mix reads the flattened frame when the fill is deferred`() {
    val composition = gridCompositionFor(fadeThroughTrack(start = half)).withEffects(listOf(compositionEffect()))

    val graph = invocationOf(composition).filterGraph

    graph shouldContain "[vflat]format=pix_fmts=yuv420p[vmixin]"
    graph shouldContain "[vmixin][2:v]blend="
  }

  @Test
  fun `a clip with no edge lays no blend`() {
    val graph = invocationOf(gridCompositionFor(gridTrack(listOf(1.seconds, 1.seconds)))).filterGraph

    graph shouldNotContain "blend="
  }

  @Test
  fun `a window that covers no slot lays no blend`() {
    val plain = gridTrack(listOf(1.seconds))
    val closing = edge(TimeRange(1.seconds - UNDER_HALF_SLOT, 1.seconds))
    closing.slots.isEmpty() shouldBe true
    val track =
      ResolvedTrack(
        plain.content,
        false,
        plain.start,
        listOf(plain.clips.single().edged(transitionOut = closing)),
        layer = null,
      )

    val invocation = invocationOf(gridCompositionFor(track))

    invocation.filterGraph shouldNotContain "blend="
    invocation.inputs.none { it.source.isColour() } shouldBe true
  }

  @Test
  fun `a clip with a clip partner splits its head off by frame count and joins its body`() {
    val track = dissolveTrack(listOf(1.seconds, 1.seconds))
    val window = track.clips[1].transitionIn!!.slots
    val frames = window.last - window.first + 1

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain "[v1]split=2[v1h][v1b]"
    graph shouldContain "[v1h]trim=end_frame=$frames,setpts=expr=PTS-STARTPTS[v1head]"
    graph shouldContain "[v1b]trim=start_frame=$frames,setpts=expr=PTS-STARTPTS[v1body]"
    graph shouldContain "[v0][v1body]concat=n=2:v=1:a=0,copy,settb=expr=1/25[vcat]"
  }

  @Test
  fun `the side lane is stamped on the slots of its window`() {
    val track = dissolveTrack(listOf(1.seconds, 1.seconds))
    val first =
      track.clips[1]
        .transitionIn!!
        .slots.first

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain "[v1head]settb=expr=1/25,setpts=expr=N+$first[vside]"
  }

  @Test
  fun `a blend of the main lane and the side lane draws the shared node with no shortest`() {
    val track = dissolveTrack(listOf(1.seconds, 1.seconds))
    val into = track.clips[1].transitionIn!!

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain "[vdismain][vdisside]" + dissolveNode(listOf(into), rate).render() + "[vdissolve]"
    graph shouldNotContain "shortest"
    graph shouldContain "[vcat]format=pix_fmts=yuv420p[vdismain]"
    graph shouldContain "[vside]format=pix_fmts=yuv420p[vdisside]"
  }

  @Test
  fun `two windows share one side lane and one blend`() {
    val track = dissolveTrack(listOf(1.seconds, 1.seconds, 1.seconds))
    val windows = track.clips.drop(1).map { it.transitionIn!! }
    val frames = windows.map { it.slots.last - it.slots.first + 1 }

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain "[v1head][v2head]concat=n=2:v=1:a=0,copy,settb=expr=1/25,setpts=expr="
    val runs =
      FrameRuns(
        listOf(
          FrameRun(0, "N+${windows[0].slots.first}"),
          FrameRun(frames[0].toInt(), "N+${windows[1].slots.first - frames[0]}"),
        ),
      )
    graph shouldContain "setpts=expr=" + escapeFilterValue(runs.on("N")) + "[vside]"
    graph.windowsOf("blend=").size shouldBe 1
    graph shouldContain dissolveNode(windows, rate).render()
  }

  @Test
  fun `a clip with a window on both ends keeps its outgoing tail whole in the main join`() {
    val track = dissolveTrack(listOf(1.seconds, 1.seconds, 1.seconds))
    val middle = track.clips[1]
    val head = middle.transitionIn!!.slots.let { it.last - it.first + 1 }

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain "[v1h]trim=end_frame=$head"
    graph shouldContain "[v0][v1body][v2body]concat=n=3:v=1:a=0"
    graph shouldContain "[v2]split=2[v2h][v2b]"
  }

  @Test
  fun `a clip that is all window adds no body to the main join`() {
    val track = dissolveTrack(listOf(1.seconds, half))

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldNotContain "v1body"
    graph shouldNotContain "v1h"
    graph shouldContain "[v1]settb=expr=1/25,setpts=expr=N+"
    graph shouldNotContain "concat=n=2:v=1"
  }

  @Test
  fun `a colour edge is drawn on the frame the dissolve produced`() {
    val closing = edge(TimeRange(1.seconds + 600.milliseconds - half, 1.seconds + 600.milliseconds))
    val track = dissolveTrack(listOf(1.seconds, 1.seconds), closing = closing)

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain "[vdissolve]format=pix_fmts=yuv420p[vmixin]"
    graph.indexOf("[vdissolve]") shouldBeGreaterThan graph.indexOf("[vdismain]")
    graph.indexOf("[vmixin]") shouldBeGreaterThan graph.indexOf("[vdissolve]")
    graph.windowsOf("blend=").size shouldBe 2
  }

  @Test
  fun `effects under the fill run on both lanes before the blend and the over ones after it`() {
    val under = compositionEffect()
    val over = fragmentEffect(FilterFragment(chain = listOf(FilterNode("vignette"))))
    val composition = gridCompositionFor(dissolveTrack(listOf(1.seconds, 1.seconds))).withEffects(listOf(under, over))

    val graph = invocationOf(composition).filterGraph

    graph shouldContain "[vcat]eq=brightness=0.1[vfx0]"
    graph shouldContain "[vside]eq=brightness=0.1[vsfx0]"
    graph.indexOf("[vsfx0]") shouldBeLessThan graph.indexOf("[vdisside]")
    graph.indexOf("vignette") shouldBeGreaterThan graph.indexOf("[vdissolve]")
  }

  @Test
  fun `a deferred fill flattens each lane before the blend`() {
    val composition =
      gridCompositionFor(
        dissolveTrack(listOf(1.seconds, 1.seconds), start = half),
      ).withEffects(listOf(compositionEffect()))

    val graph = invocationOf(composition).filterGraph

    graph shouldContain "[vflat]format=pix_fmts=yuv420p[vdismain]"
    graph shouldContain "[vflats]format=pix_fmts=yuv420p[vdisside]"
    graph shouldContain "[vbg][vfx0]overlay="
    graph shouldContain "[vbgs][vsfx0]overlay="
  }

  @Test
  fun `a clip partner lays no colour input`() {
    val invocation = invocationOf(gridCompositionFor(dissolveTrack(listOf(1.seconds, 1.seconds))))

    invocation.inputs.none { it.source.isColour() } shouldBe true
  }

  @Test
  fun `a composition effect that reads live planes opens them on both lanes`() {
    val one = gridCompositionFor(gridTrack(listOf(1.seconds, 1.seconds)))
    val two = gridCompositionFor(dissolveTrack(listOf(1.seconds, 1.seconds)))
    val look =
      ResolvedEffect(EffectId("test.live"), PlatformEffect(liveFragment(LIVE_PER_LANE)), EffectStage.Color)

    val single = liveInputsOf(one.withEffects(listOf(look)))
    val dissolved = liveInputsOf(two.withEffects(listOf(look)))

    single shouldBe LIVE_PER_LANE
    dissolved shouldBe 2 * LIVE_PER_LANE
    tooManyLiveInputs(single).shouldBeNull()
    tooManyLiveInputs(dissolved).shouldNotBeNull() shouldContain "at most $MAX_LIVE_INPUTS"
  }

  @OptIn(ExperimentalFilmstripApi::class)
  @Test
  fun `a dissolve whose second lane passes sixteen live inputs plans on the fallback form`() {
    val planning = object : PlannerCase() {}
    val filters = CATALOGUE_FILTERS + setOf("blend", "settb", "setparams", "null", "trim", "copy")
    val toolchain =
      Toolchain(
        "ffmpeg",
        "ffprobe",
        FfmpegVersion("ffmpeg version 9.0.1", 9, 0),
        filters,
        setOf("libx264", "aac"),
        setOf(LIVE_PROTOCOL),
      )
    val resolver =
      EffectResolver { spec, _, _ ->
        if (spec is LiveLook) EffectResolution.Resolved(PlatformEffect(liveFragment(LIVE_PER_LANE))) else null
      }
    val planner = FfmpegPlanner(toolchain, listOf(BuiltInEffectResolver(), resolver))
    val clip = Clip(planning.landscape)
    val joined = Clip(planning.landscape, transitionIn = Transition(TransitionKind.Dissolve, half))
    val ask = Ask(ExportSpec(), planning.device(), planning.infos, undecodable = emptyMap())

    val cut = planner.lower(Composition(listOf(Track(listOf(clip, clip))), listOf(LiveLook)), ask)
    val dissolved = planner.lower(Composition(listOf(Track(listOf(clip, joined))), listOf(LiveLook)), ask)

    cut.graph
      .shouldNotBeNull()
      .liveFallback
      .shouldBeNull()
    cut.graph
      .shouldNotBeNull()
      .liveForm
      .shouldNotBeNull()
    dissolved.verdict.shouldBeInstanceOf<Verdict.Capable>()
    dissolved.graph
      .shouldNotBeNull()
      .liveForm
      .shouldBeNull()
    dissolved.graph
      .shouldNotBeNull()
      .liveFallback
      .shouldNotBeNull() shouldContain "at most $MAX_LIVE_INPUTS"
  }

  private object LiveLook : EffectSpec {
    override val id: EffectId = EffectId("test.live-look")
  }

  private fun liveInputsOf(composition: ResolvedComposition): Int =
    GraphLowering(
      composition,
      hdrPixelFormat = null,
      readsLivePlanes = true,
      loopedReads = loopedSourcesFor(composition),
    ).build().inputs.count { it.source is InputSource.Live }

  private fun liveFragment(count: Int): FilterFragment {
    val inputs = List(count) { LiveInput("plane$it", 16, 16, 25.0, "key$it", { ByteArray(256) }, { tick -> tick }) }
    val reads = listOf(FilterBranch.INPUT) + inputs.map { it.pad }
    return FilterFragment(
      branches = listOf(FilterBranch(listOf(FilterBranch.INPUT), listOf(FilterNode("null")), listOf("out"))),
      live = LiveBranches(inputs, listOf(FilterBranch(reads, listOf(FilterNode("null")), listOf("out")))),
    )
  }

  private fun String.windowsOf(text: String): List<Int> =
    Regex(Regex.escape(text)).findAll(this).map { it.range.first }.toList()

  private companion object {
    const val LIVE_PER_LANE = 9
  }
}
