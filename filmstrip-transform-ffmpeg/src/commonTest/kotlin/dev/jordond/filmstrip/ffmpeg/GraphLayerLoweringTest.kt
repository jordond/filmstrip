package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.overlay.mergeFrameClock
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.escapeFilterValue
import dev.jordond.filmstrip.ffmpeg.internal.lowering.weightText
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.solidMediaInfoOf
import dev.jordond.filmstrip.test.everyTransitionKind
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.layerSlotsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeSortedWith
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class GraphLayerLoweringTest : PlannerCase() {
  private class Lowered(
    val composition: ResolvedComposition,
    val invocation: Invocation,
  ) {
    val graph: String get() = invocation.filterGraph

    fun written(label: String): Int = graph.indexOf("[$label]").also { it shouldNotBe -1 }

    fun windowOf(trackIndex: Int): String {
      val rate = composition.output.frameRate
      val window =
        composition.tracks[trackIndex].layerSlotsOf(rate).joinToString("+") {
          "between(${mergeFrameClock(rate)},${it.first},${it.last})"
        }
      return escapeFilterValue(window)
    }
  }

  private fun lowered(
    composition: Composition,
    known: Map<MediaSource, MediaInfo> = infos,
  ): Lowered {
    val lowered =
      planner(toolchain(LAYER_BUILD))
        .lower(composition, Ask(ExportSpec(), device(), known, undecodable = emptyMap()))
    val verdict = lowered.verdict
    if (verdict is Verdict.Incapable) fail("Expected a plan, got ${verdict.reasons.map { it.message }}")
    return Lowered(lowered.export.composition.shouldNotBeNull(), lowered.graph.shouldNotBeNull())
  }

  private fun layered(
    opacity: Float = 0.5f,
    source: MediaSource = landscape,
  ): Composition =
    compositionOf {
      clip(landscape)
      track {
        start(1.seconds)
        placement(RECT, opacity)
        clip(source)
      }
    }

  @Test
  fun `a one-clip primary with a layer never seeks input 0`() {
    lowered(compositionOf { clip(landscape) }).invocation.seeks.any { it.input == 0 } shouldBe true
    lowered(layered()).invocation.seeks.any { it.input == 0 } shouldBe false
  }

  @Test
  fun `an opaque layer that fills its rect mixes by its rect and weight on its own slots`() {
    val read = lowered(layered())
    val rect =
      read.composition.tracks[1]
        .layer
        .shouldNotBeNull()
        .pixelRectIn(read.composition.output.size)

    val inside = "between(X,${rect.left},${rect.right - 1})*between(Y,${rect.top},${rect.bottom - 1})"
    val mix = "if($inside,floor(A+(B-A)*(${weightText(layerWeightOf(0.5f))})+0.5),A)"
    read.graph shouldContain "blend=all_expr=${escapeFilterValue(mix)}:enable=${read.windowOf(1)}[l1mix]"
    read.graph shouldNotContain "overlay=x=0:y=0:eof_action=pass"
  }

  @Test
  fun `a layer whose clip leaves bars in its rect mixes through its alpha`() {
    val read = lowered(layered(source = portrait))

    val alpha = escapeFilterValue("round(val*${weightText(layerWeightOf(0.5f))})")
    read.graph shouldContain "lutyuv=a=$alpha[l1faded]"
    read.graph shouldContain "overlay=x=0:y=0:eof_action=pass:format=yuv444:alpha=straight:enable=${read.windowOf(1)}"
    read.graph shouldNotContain "blend=all_expr=if(between(X"
  }

  @Test
  fun `a layer at full opacity keeps its alpha as it is`() {
    lowered(layered(opacity = 1f, source = portrait)).graph shouldNotContain "lutyuv=a="
  }

  @Test
  fun `a layer clip is placed on a transparent full chroma frame and reads none of the fill`() {
    val read =
      lowered(
        compositionOf {
          clip(portrait)
          fill(Fill.Blurred())
          track {
            placement(RECT)
            clip(portrait)
          }
        },
      )

    read.graph shouldContain "format=pix_fmts=yuva444p,scale="
    read.graph shouldContain ":color=black@0,setsar=r=1"
    read.graph shouldNotContain "[l1v0bg]"
  }

  @Test
  fun `two layers mix in list order onto one lifted frame`() {
    val read =
      lowered(
        compositionOf {
          clip(landscape)
          track {
            placement(RECT)
            clip(portrait)
          }
          track(TrackContent.Video) {
            start(500.milliseconds)
            placement(NormalizedRect(0.1f, 0.5f, 0.45f, 0.9f), 0.25f)
            clip(landscape)
          }
        },
      )

    listOf(read.written("vlayered"), read.written("l1mix"), read.written("l2mix"), read.written("vlayers"))
      .shouldBeSortedWith(naturalOrder())
    read.graph shouldContain "[l2v0]tpad=start=15:color=black@0"
  }

  @Test
  fun `the held tail and the colour edges finish the primary before the first layer`() {
    val read =
      lowered(
        compositionOf {
          clip(landscape) { transitionIn(TransitionKind.Dissolve, 500.milliseconds) }
          track {
            start(2.seconds)
            placement(RECT)
            clip(landscape)
          }
        },
      )

    read.written("vheld") shouldBeLessThan read.written("vlayered")
    read.graph.indexOf("[vmixin]") shouldBeLessThan read.written("vlayered")
    read.graph.substringAfter("[vlayers]") shouldNotContain "tpad=stop_mode=clone"
  }

  @Test
  fun `a gap on a layer is a transparent frame the mix is not enabled over`() {
    val read =
      lowered(
        compositionOf {
          clip(landscape)
          track {
            placement(RECT)
            clip(portrait)
            clip(music)
            clip(portrait)
          }
        },
      )

    read.graph shouldContain "color=c=black@0:s="
    read.graph shouldContain "[l1v1clear]"
    read.windowOf(1).split("between(").size shouldBe 3
  }

  @Test
  fun `the composition's under fill effects run on each layer in its alpha format`() {
    val read =
      lowered(
        compositionOf {
          clip(landscape)
          effects { add(Brightness(1.2f)) }
          track {
            placement(RECT)
            clip(landscape)
          }
        },
      )

    read.graph shouldContain "[vl1fx0]"
    read.graph shouldContain "[vfx0]"
  }

  @Test
  fun `a layer track mixes its sound in unless its content is video`() {
    fun sounding(content: TrackContent): String =
      lowered(
        compositionOf {
          clip(landscape)
          track(content) {
            placement(RECT)
            clip(portrait)
          }
        },
      ).graph

    sounding(TrackContent.AudioAndVideo) shouldContain "[1:a:0]"
    sounding(TrackContent.Video) shouldNotContain "[1:a:0]"
  }

  @Test
  fun `a layer at opacity zero draws nothing`() {
    val read = lowered(layered(opacity = 0f))

    read.graph shouldNotContain "vlayered"
    read.graph shouldNotContain "[l1"
  }

  @Test
  fun `a layer of a solid fills its rect`() {
    val solid = MediaSource.Solid(ArgbColor(0xFF4060A0.toInt()), 2.seconds)
    val composition =
      compositionOf {
        clip(landscape)
        track {
          placement(RECT)
          clip(solid)
        }
      }

    lowered(composition, infos + (solid to solidMediaInfoOf(solid))).graph shouldContain "blend=all_expr=if(between(X"
  }

  @Test
  fun `refuses a layer on a build with no blend filter`() {
    val lowered =
      planner(toolchain(CATALOGUE_FILTERS))
        .lower(layered(), Ask(ExportSpec(), device(), infos, undecodable = emptyMap()))

    lowered.verdict
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .single()
      .message shouldContain "blend"
  }

  @Test
  fun `a layer and the primary each with a dissolve share one graph with unique labels`() {
    val read =
      lowered(
        compositionOf {
          clip(landscape)
          clip(landscape) { transitionIn(TransitionKind.Dissolve, 500.milliseconds) }
          track {
            placement(RECT)
            clip(portrait)
            clip(portrait) { transitionIn(TransitionKind.Dissolve, 500.milliseconds) }
          }
        },
      )

    val labels = Regex("\\[([a-z0-9]+)\\]").findAll(read.graph).map { it.groupValues[1] }.toList()
    val produced = Regex("\\[([a-z0-9]+)\\](?=[;\\n]|$)").findAll(read.graph).map { it.groupValues[1] }.toList()
    produced.size shouldBe produced.toSet().size
    labels.any { it.startsWith("l1") } shouldBe true
    read.graph shouldContain "[l1mix]"
  }

  @Test
  fun `a layer clip with a dissolve in names its own lane labels`() {
    val read =
      lowered(
        compositionOf {
          clip(landscape)
          track {
            placement(RECT)
            clip(portrait)
            clip(portrait) { transitionIn(TransitionKind.Dissolve, 500.milliseconds) }
          }
        },
      )

    read.graph shouldContain "[l1d"
    read.graph shouldNotContain "[vd"
  }

  @Test
  fun `a layer that starts late dissolves after the lead`() {
    val read =
      lowered(
        compositionOf {
          clip(landscape)
          track {
            start(1.seconds)
            placement(RECT)
            clip(portrait)
            clip(portrait) { transitionIn(TransitionKind.Dissolve, 500.milliseconds) }
          }
        },
      )

    read.written("l1dismain") shouldBeGreaterThan read.written("l1lead")
  }

  @Test
  fun `a layer that starts late mixes its colour edge after the lead`() {
    val read =
      lowered(
        compositionOf {
          clip(landscape)
          track {
            start(1.seconds)
            placement(RECT)
            clip(portrait) { transitionIn(TransitionKind.FadeThrough(ArgbColor(0xFF000000)), 500.milliseconds) }
          }
        },
      )

    read.written("vmixin") shouldBeGreaterThan read.written("l1lead")
  }

  @Test
  fun `a layer edge lowers to one chain however long it runs`() {
    fun chainsOf(edge: Duration): Int =
      lowered(
        compositionOf {
          clip(landscape)
          track {
            placement(RECT)
            clip(portrait) { transitionIn(TransitionKind.Slide(TransitionEdge.Start), edge) }
          }
        },
      ).graph.split(';').size

    chainsOf(1.seconds) shouldBe chainsOf(500.milliseconds)
  }

  @Test
  fun `every transition kind lowers at a layer's first and last edge`() {
    everyTransitionKind.forEach { kind ->
      listOf(true, false).forEach { opening ->
        val composition =
          compositionOf {
            clip(landscape)
            track {
              placement(RECT)
              clip(portrait) {
                if (opening) transitionIn(kind, 500.milliseconds) else transitionOut(kind, 500.milliseconds)
              }
            }
          }

        withClue("$kind ${if (opening) "in" else "out"}") { lowered(composition).graph shouldContain "[l1mix]" }
      }
    }
  }

  @Test
  fun `a beneath wipe cuts the layer with one geq over the edge and no colour input`() {
    val read =
      lowered(
        compositionOf {
          clip(landscape)
          track {
            placement(RECT)
            clip(portrait) { transitionIn(TransitionKind.Wipe(TransitionEdge.Start), 500.milliseconds) }
          }
        },
      )

    read.graph shouldContain "geq="
    read.graph shouldNotContain "crop="
    read.graph shouldContain "[l1edged]"
  }

  @Test
  fun `a beneath dissolve weighs only its own slots and the rest of the layer keeps its steady weight`() {
    val read =
      lowered(
        compositionOf {
          clip(landscape)
          track {
            placement(RECT)
            clip(landscape) { transitionIn(TransitionKind.Dissolve, 500.milliseconds) }
          }
        },
      )

    val blends = read.graph.split(';').filter { it.contains("blend=all_expr=") }
    blends.size shouldBe 2
    val (steady, edge) = blends
    steady shouldContain "not("
    steady shouldNotContain "lerp"
    edge shouldNotContain "not("
    edge shouldContain "between("
  }

  private companion object {
    val RECT = NormalizedRect(0.5f, 0.1f, 0.9f, 0.5f)
    val LAYER_BUILD = CATALOGUE_FILTERS + "blend"
  }
}
