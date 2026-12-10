package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.lowering.lightOverFilterNames
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class GraphHdrLayerLoweringTest : PlannerCase() {
  private fun graphOf(
    composition: Composition,
    filters: Set<String> = LIGHT_BUILD,
  ): String {
    val lowering =
      planner(toolchain(filters)).lower(
        composition,
        Ask(
          ExportSpec(hdr = HdrMode.KeepHdr),
          device(listOf(VideoCodec.H264, VideoCodec.Hevc), supportsHdrEncoding = true),
          infos,
          undecodable = emptyMap(),
        ),
      )
    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    return lowering.graph!!.filterGraph
  }

  private fun layered(layers: Int = 1): Composition =
    compositionOf {
      clip(graded)
      repeat(layers) { index ->
        track {
          start((index + 1).seconds)
          placement(RECT, 0.5f)
          clip(graded)
        }
      }
    }

  @Test
  fun `a layer on a kept HDR grade mixes in light over its own run only`() {
    val graph = graphOf(layered())

    graph shouldContain "maskedmerge"
    graph shouldContain "trim=start_frame="
    graph shouldNotContain "overlay=x=0:y=0:eof_action=pass"
    graph shouldNotContain "blend=all_expr=if(between(X"
    Regex("maskedmerge").findAll(graph).count() shouldBe 1
  }

  @Test
  fun `a segment mixes each layer active in it and no more`() {
    val graph = graphOf(layered(layers = 2))

    Regex("maskedmerge").findAll(graph).count() shouldBe 4
  }

  @Test
  fun `a host without the light filters refuses the layer`() {
    val lowering =
      planner(toolchain(LIGHT_BUILD - "maskedmerge")).lower(
        layered(),
        Ask(
          ExportSpec(hdr = HdrMode.KeepHdr),
          device(listOf(VideoCodec.H264, VideoCodec.Hevc), supportsHdrEncoding = true),
          infos,
          undecodable = emptyMap(),
        ),
      )

    lowering.verdict.shouldBeInstanceOf<Verdict.Incapable>()
  }

  private companion object {
    val RECT = NormalizedRect(0.5f, 0.1f, 0.9f, 0.5f)
    val LIGHT_BUILD =
      CATALOGUE_FILTERS + "blend" + HdrTransfer.entries.flatMap { lightOverFilterNames(it) }
  }
}
