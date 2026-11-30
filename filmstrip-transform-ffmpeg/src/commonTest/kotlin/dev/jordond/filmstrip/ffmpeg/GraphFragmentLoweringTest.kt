package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.effect.AuxInput
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FilterCrop
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test

/**
 * How effect fragments lower: merging effects, crops laid back where they were cut, and what runs
 * after the merge.
 */
class GraphFragmentLoweringTest : GraphLoweringCase() {
  // A chain's input labels link to its first filter, so an effect bringing both a chain and a merge
  // cannot have the chain written between the labels and the merge. ffmpeg refuses that graph
  // outright, and nothing in the catalogue produces one today, so this builds the shape by hand.
  @Test
  fun `flushes a merging composition effect's chain onto its own pad`() {
    val merging =
      ResolvedEffect(
        specId = EffectId("test.merging"),
        effect =
          PlatformEffect(
            FilterFragment(
              chain = listOf(FilterNode("eq", "brightness" to "0.1")),
              auxInputs = listOf(AuxInput(ImageSource.of("/logo.png"))),
              merge = FilterNode("overlay", "x" to "0", "y" to "0"),
            ),
          ),
        stage = EffectStage.Composite,
      )

    val graph = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(merging))

    graph shouldContain "eq=brightness=0.1[vfx0pre]"
    graph shouldContain "[vfx0pre][vfx0a0]overlay=x=0:y=0:format=yuv420:alpha=straight[vfx0]"
  }

  // The branch closes on a setpts back to its own first frame, and says so, so that a preview can
  // open the image at the scrub and have the move come back off before the merge lines the frames
  // up. An export reads the image from zero, where the node changes nothing.
  @Test
  fun `rebases an overlay's own branch onto its first frame`() {
    val overlay =
      ResolvedEffect(
        specId = EffectId("test.overlay"),
        effect =
          PlatformEffect(
            FilterFragment(
              auxInputs =
                listOf(
                  AuxInput(ImageSource.of("/logo.png"), listOf(FilterNode("format", "pix_fmts" to "rgba"))),
                ),
              merge = FilterNode("overlay", "x" to "0", "y" to "0"),
            ),
          ),
        stage = EffectStage.Composite,
      )

    val invocation = invocationFor(fill = Fill.Solid(0), compositionEffects = listOf(overlay))

    invocation.filterGraph shouldContain "format=pix_fmts=rgba,setpts=expr=PTS-STARTPTS[vfx0a0]"
    invocation.inputs.single { it.source is InputSource.OfImage }.rebased shouldBe true
    invocation.inputs.first().rebased shouldBe false
  }

  // An effect contributing nothing ahead of its merge reads the pad it was handed, which is every
  // overlay in the catalogue and leaves the graph they have always written unchanged.
  @Test
  fun `leaves a merging effect with no chain reading the pad it was handed`() {
    val overlay =
      ResolvedEffect(
        specId = EffectId("test.overlay"),
        effect =
          PlatformEffect(
            FilterFragment(
              auxInputs = listOf(AuxInput(ImageSource.of("/logo.png"))),
              merge = FilterNode("overlay", "x" to "0", "y" to "0"),
            ),
          ),
        stage = EffectStage.Composite,
      )

    val graph = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(overlay))

    graph shouldNotContain "vfx0pre"
    graph shouldContain "[vfx0a0]overlay=x=0:y=0:format=yuv420:alpha=straight[vfx0]"
  }

  // Pinned against the graph the lowering wrote before fragments could crop or run nodes after their
  // merge, at both places a fragment is lowered, with and without a merge.
  @Test
  fun `a fragment with no crop and nothing after its merge lowers as it always has`() {
    val effects = listOf(compositionEffect(), chainedOverlay())

    val graph = invocationFor(fill = Fill.Solid(0), compositionEffects = effects, clipEffects = effects).filterGraph

    graph shouldBe
      listOf(
        "[0:v]trim=start=0.000000:end=2.000000,setpts=expr=PTS-STARTPTS,eq=brightness=0.1,eq=contrast=1.2[v0m0pre]",
        "[1:v]setpts=expr=PTS-STARTPTS[v0m0a0]",
        "[v0m0pre][v0m0a0]overlay=x=0:y=0:format=yuv420:alpha=straight[v0m0]",
        "[v0m0]" + containedTail("black@0") + ",setsar=r=1," +
          "setpts=expr=PTS+eq(PTS\\,PREV_INPTS)*ceil(1/(30*TB)),fps=fps=30,tpad=stop_mode=clone:stop=2," +
          "trim=end_frame=60,setpts=expr=PTS-STARTPTS,format=pix_fmts=yuva420p[v0]",
        "[v0]eq=brightness=0.1[vfx0]",
        "color=c=0x000000:s=1920x1080:r=30[vbg]",
        "[vbg][vfx0]overlay=shortest=1:format=yuv420:alpha=straight,format=pix_fmts=yuv420p[vflat]",
        "[vflat]eq=contrast=1.2[vfx1pre]",
        "[2:v]setpts=expr=PTS-STARTPTS[vfx1a0]",
        "[vfx1pre][vfx1a0]overlay=x=0:y=0:format=yuv420:alpha=straight[vfx1]",
        "[vfx1]trim=end=2.000000,setpts=expr=PTS-STARTPTS[vout]",
      ).joinToString(";")
  }

  @Test
  fun `a composition fragment with a crop works on the region and lays it back where it was cut`() {
    val graph = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(croppedOverlay()))

    graph.shouldContainInOrder(
      "split=2[vfx0base][vfx0crop]",
      "[vfx0crop]crop=w=400:h=200:x=100:y=50:exact=1,format=pix_fmts=gbrpf32le[vfx0pre]",
      "[1:v]setpts=expr=PTS-STARTPTS[vfx0a0]",
      "[vfx0pre][vfx0a0]overlay=x=0:y=0:format=auto:alpha=straight,format=pix_fmts=yuv420p[vfx0fx]",
      "[vfx0base]format=pix_fmts=yuva420p,negate=components=a[vfx0flip]",
      "[vfx0flip][vfx0stamp]overlay=x=100:y=50:format=yuv420:alpha=straight,negate=components=a[vfx0clear]",
      "[vfx0clear][vfx0lay]overlay=x=100:y=50:format=yuv420:alpha=straight[vfx0]",
    )
  }

  @Test
  fun `a clip fragment with a crop flushes what is waiting onto the pad it splits`() {
    val graph = invocationFor(fill = Fill.Solid(0), clipEffects = listOf(croppedOverlay())).filterGraph

    graph.shouldContainInOrder(
      "[0:v]trim=start=0.000000:end=2.000000,setpts=expr=PTS-STARTPTS[v0m0in]",
      "[v0m0in]split=2[v0m0base][v0m0crop]",
      "[v0m0crop]crop=w=400:h=200:x=100:y=50:exact=1,format=pix_fmts=gbrpf32le[v0m0pre]",
      "[1:v]setpts=expr=PTS-STARTPTS[v0m0a0]",
      "[v0m0pre][v0m0a0]overlay=x=0:y=0:format=auto:alpha=straight,format=pix_fmts=yuv420p[v0m0fx]",
      "[v0m0base]format=pix_fmts=yuva420p,negate=components=a[v0m0flip]",
      "[v0m0flip][v0m0stamp]overlay=x=100:y=50:format=yuv420:alpha=straight,negate=components=a[v0m0clear]",
      "[v0m0clear][v0m0lay]overlay=x=100:y=50:format=yuv420:alpha=straight[v0m0]",
      "[v0m0]scale=",
    )
  }

  @Test
  fun `the region a fragment crops is smaller than the frame`() {
    val output = Size(1920, 1080)

    val graph = graphFor(fill = Fill.Solid(0), output = output, compositionEffects = listOf(croppedOverlay()))

    val (width, height) = checkNotNull(Regex("crop=w=(\\d+):h=(\\d+)").find(graph)).destructured
    withClue("crop ${width}x$height") { (width.toInt() < output.width && height.toInt() < output.height) shouldBe true }
  }

  @Test
  fun `a crop naming no position is laid back centred`() {
    val crop = FilterCrop(width = "64", height = "64")
    val centred = fragmentEffect(FilterFragment(chain = listOf(FilterNode("negate")), crop = crop))

    val graph = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(centred))

    graph shouldContain
      "[vfx0crop]crop=w=64:h=64:x=2*floor(((in_w-out_w)/2)/2):y=2*floor(((in_h-out_h)/2)/2):exact=1,negate[vfx0fx]"
    graph shouldContain
      "[vfx0clear][vfx0lay]overlay=x=2*floor(((W-w)/2)/2):y=2*floor(((H-h)/2)/2):format=yuv420:alpha=straight[vfx0]"
  }

  @Test
  fun `a crop is made exact so it cuts where the recombine lays the region back`() {
    val graph = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(croppedOverlay()))

    graph shouldContain "[vfx0crop]crop=w=400:h=200:x=100:y=50:exact=1,"
    graph shouldContain "[vfx0clear][vfx0lay]overlay=x=100:y=50:format=yuv420:alpha=straight[vfx0]"
  }

  @Test
  fun `a crop that already says whether it is exact is left as given`() {
    val crop = FilterCrop(width = "64", height = "64", x = "8", y = "4", exact = false)
    val given = fragmentEffect(FilterFragment(chain = listOf(FilterNode("negate")), crop = crop))

    val graph = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(given))

    graph shouldContain "[vfx0crop]crop=w=64:h=64:x=8:y=4:exact=0,negate[vfx0fx]"
    graph shouldNotContain "exact=1"
  }

  @Test
  fun `an odd crop position is moved onto the even pixel both filters agree on`() {
    val crop = FilterCrop(width = "20", height = "20", x = "11", y = "13")
    val odd = fragmentEffect(FilterFragment(chain = listOf(FilterNode("negate")), crop = crop))
    val expression = FilterCrop(width = "20", height = "20", x = "7+t", y = "5")
    val computed = fragmentEffect(FilterFragment(chain = listOf(FilterNode("negate")), crop = expression))

    val graph = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(odd, computed))

    graph shouldContain "[vfx0crop]crop=w=20:h=20:x=10:y=12:exact=1,negate[vfx0fx]"
    graph shouldContain "[vfx0clear][vfx0lay]overlay=x=10:y=12:format=yuv420:alpha=straight[vfx0]"
    graph shouldContain "[vfx1crop]crop=w=20:h=20:x=2*floor((7+t)/2):y=4:exact=1,negate[vfx1fx]"
    graph shouldContain "[vfx1clear][vfx1lay]overlay=x=2*floor((7+t)/2):y=4:format=yuv420:alpha=straight[vfx1]"
  }

  @Test
  fun `post runs after the merge, or after the chain when there is none`() {
    val merging =
      fragmentEffect(
        FilterFragment(
          auxInputs = listOf(AuxInput(ImageSource.of("/logo.png"))),
          merge = FilterNode("overlay", "x" to "0", "y" to "0"),
          post = listOf(FilterNode("format", "pix_fmts" to "yuv420p")),
        ),
      )
    val chained =
      fragmentEffect(FilterFragment(chain = listOf(FilterNode("negate")), post = listOf(FilterNode("hflip"))))

    val composition = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(merging, chained))
    val clip = invocationFor(fill = Fill.Solid(0), clipEffects = listOf(chained, merging)).filterGraph

    composition shouldContain "[vfx0a0]overlay=x=0:y=0:format=yuv420:alpha=straight,format=pix_fmts=yuv420p[vfx0]"
    composition shouldContain "[vfx0]negate,hflip[vfx1]"
    clip shouldContain "setpts=expr=PTS-STARTPTS,negate,hflip[v0m0pre]"
    clip shouldContain "[v0m0pre][v0m0a0]overlay=x=0:y=0:format=yuv420:alpha=straight,format=pix_fmts=yuv420p[v0m0]"
  }

  private fun String.shouldContainInOrder(vararg parts: String) {
    var from = 0
    parts.forEach { part ->
      val at = indexOf(part, from)
      withClue("expected \"$part\" after index $from in $this") { (at >= 0) shouldBe true }
      from = at + part.length
    }
  }

  private fun croppedOverlay(): ResolvedEffect =
    fragmentEffect(
      FilterFragment(
        chain = listOf(FilterNode("format", "pix_fmts" to "gbrpf32le")),
        auxInputs = listOf(AuxInput(ImageSource.of("/logo.png"))),
        merge = FilterNode("overlay", "x" to "0", "y" to "0"),
        crop = FilterCrop(width = "400", height = "200", x = "100", y = "50"),
        post = listOf(FilterNode("format", "pix_fmts" to "yuv420p")),
      ),
    )

  private fun chainedOverlay(): ResolvedEffect =
    ResolvedEffect(
      specId = EffectId("test.chained"),
      effect =
        PlatformEffect(
          FilterFragment(
            chain = listOf(FilterNode("eq", "contrast" to "1.2")),
            auxInputs = listOf(AuxInput(ImageSource.of("/logo.png"))),
            merge = FilterNode("overlay", "x" to "0", "y" to "0"),
          ),
        ),
      stage = EffectStage.Composite,
    )
}
