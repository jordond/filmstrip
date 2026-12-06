package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.GraphLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MixSide
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.internal.lowering.transitionMixNode
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class GraphTransitionLoweringTest : GraphLoweringCase() {
  private val rate = FrameRate.of(GRID_RATE)
  private val coral = ArgbColor(0xFFFF7F50.toInt())
  private val half = 200.milliseconds

  private fun edge(window: TimeRange): ResolvedTransition =
    ResolvedTransition(
      kind = TransitionKind.Dissolve,
      window = window,
      slots = outputSlotsOf(window, rate),
      easing = Easing.Linear,
      partner = TransitionPartner.Colour(coral),
    )

  private fun ResolvedClip.edged(
    transitionIn: ResolvedTransition? = null,
    transitionOut: ResolvedTransition? = null,
  ): ResolvedClip =
    ResolvedClip(
      source = source,
      info = info,
      start = start,
      end = end,
      effects = effects,
      gain = gain,
      startsAtKeyFrame = startsAtKeyFrame,
      span = span,
      sourceIndex = sourceIndex,
      placement = placement,
      transitionIn = transitionIn,
      transitionOut = transitionOut,
    )

  private fun fadeThroughTrack(start: Duration = Duration.ZERO): ResolvedTrack {
    val plain = gridTrack(listOf(1.seconds, 1.seconds), start)
    val (first, second) = plain.clips
    val join = second.span.start
    return ResolvedTrack(
      content = plain.content,
      looping = false,
      start = plain.start,
      clips =
        listOf(
          first.edged(transitionOut = edge(TimeRange(join - half, join))),
          second.edged(transitionIn = edge(TimeRange(join, join + half))),
        ),
    )
  }

  private fun invocationOf(composition: ResolvedComposition): Invocation =
    GraphLowering(composition, hdrPixelFormat = null, loopedReads = loopedSourcesFor(composition)).build()

  private fun ResolvedComposition.withEffects(effects: List<ResolvedEffect>): ResolvedComposition =
    ResolvedComposition(
      tracks = tracks,
      compositionEffects = effects,
      output = output,
      layoutSize = layoutSize,
      fill = fill,
      duration = duration,
      hdr = hdr,
      hdrTransfer = hdrTransfer,
      path = path,
      audio = audio,
      adjustments = adjustments,
      encoderName = encoderName,
    )

  private fun InputSource.isColour(): Boolean = this is InputSource.Generated && description.startsWith("color=")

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
      "[${first + 1}:v]" + transitionMixNode(into, rate, MixSide.Later).render() + "[vmix${first + 1}]"
    graph shouldContain "[$first:v]" + transitionMixNode(out, rate, MixSide.Earlier).render() + "[vmix$first]"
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
      ResolvedTrack(plain.content, false, plain.start, listOf(plain.clips.single().edged(transitionOut = closing)))

    val invocation = invocationOf(gridCompositionFor(track))

    invocation.filterGraph shouldNotContain "blend="
    invocation.inputs.none { it.source.isColour() } shouldBe true
  }
}
