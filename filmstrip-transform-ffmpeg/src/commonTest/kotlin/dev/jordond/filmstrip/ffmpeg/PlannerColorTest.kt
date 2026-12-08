package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.SMPTE_C_PRIMARIES
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.color.Invert
import dev.jordond.filmstrip.effects.filters.FilterEffectResolver
import dev.jordond.filmstrip.effects.filters.film.Film
import dev.jordond.filmstrip.effects.geometry.Flip
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegPlanner
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.SD_COLOR_FILTER
import dev.jordond.filmstrip.ffmpeg.internal.lowering.SdColor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.bt709Tags
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ffmpegEncoderNamed
import dev.jordond.filmstrip.ffmpeg.internal.lowering.filterNames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.lightMixFilterNames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.FlipAxis
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.hdr.TONE_MAP_BT2020_TO_BT709
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class PlannerColorTest : PlannerCase() {
  @Test
  fun `tone-maps only the clip that carries a grade`() {
    val composition = Composition(listOf(Track(listOf(Clip(graded), Clip(landscape)))))

    val graph = capableGraph(composition, ExportSpec(), toolchain(TONE_MAPPING))

    val matrix = TONE_MAP_BT2020_TO_BT709.red
    Regex("geq=").findAll(graph).count() shouldBe 1
    Regex("colorchannelmixer=rr=${matrix.r}:rg=${matrix.g}:rb=${matrix.b}").findAll(graph).count() shouldBe 1
    Regex("setparams=color_primaries=bt709:color_trc=bt709:colorspace=bt709:range=tv").findAll(graph).count() shouldBe 2
    graph shouldNotContain "zscale"
    graph shouldNotContain "tonemap"
  }

  @Test
  fun `reports the tone map it performs`() {
    val composition = Composition(listOf(Track(listOf(Clip(graded, effects = listOf(Rotate(90)))))))

    val verdict =
      planner(
        toolchain(TONE_MAPPING),
      ).lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).verdict

    verdict.shouldBeInstanceOf<Verdict.Degraded>().adjustments.map { it.kind } shouldBe
      listOf(AdjustmentKind.HdrToneMapped)
  }

  @Test
  fun `refuses a graded source on a build that cannot run the tone curve`() {
    val composition = Composition(listOf(Track(listOf(Clip(graded, effects = listOf(Rotate(90)))))))

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeInstanceOf<FilmstripError.InvalidComposition>().message shouldContain
      "neither encode it nor tone-map it"
  }

  @Test
  fun `keeps hdr and writes the encoder's own pixel format when the device can encode it`() {
    val source = MediaSource.ofPath("/clips/graded-mpeg2.mov")
    val composition = Composition(listOf(Track(listOf(Clip(source)))))
    val device = device(listOf(VideoCodec.H264, VideoCodec.Hevc), supportsHdrEncoding = true)
    val sourceInfos =
      infos + (source to info(Size(1920, 1080), 4_000.milliseconds, hdr = HdrTransfer.Pq, codec = "mpeg2video"))

    val lowering =
      planner().lower(
        composition,
        Ask(ExportSpec(hdr = HdrMode.KeepHdr), device, sourceInfos, undecodable = emptyMap()),
      )

    val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.output.videoCodec shouldBe VideoCodec.Hevc

    val invocation = lowering.graph!!
    invocation.hdrTransfer shouldBe HdrTransfer.Pq
    val encoder = checkNotNull(ffmpegEncoderNamed(invocation.videoEncoder!!))
    invocation.filterGraph shouldContain "format=pix_fmts=${encoder.hdrPixelFormat}"
  }

  @Test
  fun `carries HLG rather than assuming PQ`() {
    val hlg = MediaSource.ofPath("/clips/hlg.mov")
    val composition = Composition(listOf(Track(listOf(Clip(hlg)))))
    val device = device(listOf(VideoCodec.H264, VideoCodec.Hevc), supportsHdrEncoding = true)
    val hlgInfos = infos + (hlg to info(Size(1920, 1080), 4_000.milliseconds, hdr = HdrTransfer.Hlg))

    val lowering =
      planner().lower(
        composition,
        Ask(ExportSpec(hdr = HdrMode.KeepHdr), device, hlgInfos, undecodable = emptyMap()),
      )

    lowering.graph!!.hdrTransfer shouldBe HdrTransfer.Hlg
  }

  @Test
  fun `refuses a clip on SD primaries on a build missing any filter it lowers to`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))
    val color = SdColor(SMPTE_C_PRIMARIES, "smpte170m")

    color.filterNames() shouldBe setOf("pad", SD_COLOR_FILTER, "crop", "setparams")
    color.filterNames().forEach { filter ->
      val verdict =
        planner(toolchain(SD_FILTERS - filter))
          .lower(
            composition,
            Ask(ExportSpec(), device(), infos, undecodable = emptyMap()),
            sdColors =
              mapOf(landscape to color),
          ).verdict

      val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
      reason.shouldBeInstanceOf<FilmstripError.ToolchainMissing>().message shouldContain "no $filter filter"
    }
  }

  @Test
  fun `one SD colour keeps its tags while anything beside it writes BT709`() {
    fun lowered(
      vararg clips: Clip,
      sdColors: Map<MediaSource, SdColor>,
    ): Invocation =
      checkNotNull(
        planner(toolchain(SD_FILTERS))
          .lower(
            Composition(listOf(Track(clips.toList()))),
            Ask(ExportSpec(), device(), infos, undecodable = emptyMap()),
            sdColors = sdColors,
          ).graph,
      )
    val sd = mapOf<MediaSource, SdColor>(landscape to SdColor(SMPTE_C_PRIMARIES, "smpte170m"))

    val kept = lowered(Clip(landscape), Clip(landscape), sdColors = sd)
    kept.filterGraph shouldNotContain bt709Tags().render()
    kept.previewColor.single().name shouldBe SD_COLOR_FILTER
    kept.filterGraph shouldNotContain SD_COLOR_FILTER

    val beside = lowered(Clip(landscape), Clip(portrait), sdColors = sd)
    beside.filterGraph shouldContain bt709Tags().render()
    beside.previewColor shouldBe emptyList()
    beside.filterGraph shouldContain "colorspace=ispace=smpte170m:iprimaries=smpte170m"
    Regex("colorspace=ispace").findAll(beside.filterGraph).count() shouldBe 1
  }

  @Test
  fun `one SD colour writes BT709 only under an effect that draws`() {
    val sd = mapOf<MediaSource, SdColor>(landscape to SdColor(SMPTE_C_PRIMARIES, "smpte170m"))

    fun lowered(composition: Composition): Invocation =
      checkNotNull(
        planner(toolchain(CATALOGUE_FILTERS + SD_FILTERS))
          .lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap()), sdColors = sd)
          .graph,
      )

    fun onClip(vararg effects: EffectSpec) =
      Composition(listOf(Track(listOf(Clip(landscape, effects = effects.toList())))))

    listOf(
      onClip(Brightness(1f)),
      onClip(Brightness(2f), Brightness(0.5f)),
      onClip(Invert(), Invert()),
      onClip(Flip(FlipAxis.Horizontal)),
      onClip(Rotate(90)),
      onClip(Scale(360)),
    ).forEach { composition ->
      val kept = lowered(composition)
      kept.filterGraph shouldNotContain bt709Tags().render()
      kept.filterGraph shouldNotContain SD_COLOR_FILTER
    }

    listOf(
      onClip(Invert()),
      onClip(Brightness(1.5f)),
      onClip(TextOverlay("hi")),
      onClip(Flip(FlipAxis.Horizontal), Invert()),
      Composition(listOf(Track(listOf(Clip(landscape)), effects = listOf(Invert())))),
      Composition(listOf(Track(listOf(Clip(landscape)))), effects = listOf(Invert())),
    ).forEach { composition ->
      val moved = lowered(composition)
      moved.filterGraph shouldContain bt709Tags().render()
      moved.previewColor shouldBe emptyList()
      moved.filterGraph shouldContain "colorspace=ispace=smpte170m:iprimaries=smpte170m"
    }
  }

  @Test
  fun `one SD colour writes BT709 under a coloured fill a viewer can see`() {
    val sd = mapOf<MediaSource, SdColor>(landscape to SdColor(SMPTE_C_PRIMARIES, "smpte170m"))

    fun lowered(
      fill: Fill,
      frame: OutputFrame = OutputFrame.Fixed(Size(640, 640)),
    ): Invocation =
      checkNotNull(
        planner(toolchain(CATALOGUE_FILTERS + SD_FILTERS))
          .lower(
            Composition(listOf(Track(listOf(Clip(landscape)))), fill = fill, frame = frame),
            Ask(ExportSpec(), device(), infos, undecodable = emptyMap()),
            sdColors = sd,
          ).graph,
      )

    val moved = lowered(Fill.Solid(ArgbColor(0xFFC84632)))
    moved.filterGraph shouldContain bt709Tags().render()
    moved.previewColor shouldBe emptyList()
    moved.filterGraph shouldContain "colorspace=ispace=smpte170m:iprimaries=smpte170m"

    listOf(
      lowered(Fill.Solid(ArgbColor(0xFF808080))),
      lowered(Fill.Black),
      lowered(Fill.Solid(ArgbColor(0xFFC84632)), OutputFrame.Auto),
    ).forEach { kept ->
      kept.filterGraph shouldNotContain bt709Tags().render()
      kept.filterGraph shouldNotContain SD_COLOR_FILTER
      kept.previewColor.single().name shouldBe SD_COLOR_FILTER
    }
  }

  @Test
  fun `plans a fade through on a kept hdr grade in light and once tone mapped in codes`() {
    val composition = Composition(listOf(Track(listOf(fadedClip(graded)))))
    val device = device(listOf(VideoCodec.H264, VideoCodec.Hevc), supportsHdrEncoding = true)
    val withBlend = toolchain(TONE_MAPPING + "blend" + lightMixFilterNames(HdrTransfer.Pq))

    val kept =
      planner(
        withBlend,
      ).lower(composition, Ask(ExportSpec(hdr = HdrMode.KeepHdr), device, infos, undecodable = emptyMap()))
    kept.verdict.shouldBeInstanceOf<Verdict.Capable>()
    kept.graph.shouldNotBeNull().filterGraph shouldContain "all_expr=A+(B-A)*("

    val mapped = planner(withBlend).lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap()))
    mapped.verdict
      .shouldBeInstanceOf<Verdict.Degraded>()
      .adjustments
      .map { it.kind } shouldBe
      listOf(AdjustmentKind.HdrToneMapped)
    mapped.graph.shouldNotBeNull().filterGraph shouldContain "blend"
  }

  @Test
  fun `refuses a fade through on a build with no blend filter`() {
    val composition = Composition(listOf(Track(listOf(fadedClip(landscape)))))

    val verdict =
      planner(
        toolchain(CATALOGUE_FILTERS - "blend"),
      ).lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeInstanceOf<FilmstripError.ToolchainMissing>().message shouldContain "no blend filter"
  }

  @Test
  fun `refuses a fade through on a kept hdr grade on a build missing a light mix filter`() {
    val composition = Composition(listOf(Track(listOf(fadedClip(graded)))))
    val device = device(listOf(VideoCodec.H264, VideoCodec.Hevc), supportsHdrEncoding = true)
    val needed = lightMixFilterNames(HdrTransfer.Pq)

    needed.forEach { filter ->
      val verdict =
        planner(toolchain(TONE_MAPPING + "blend" + needed - filter))
          .lower(composition, Ask(ExportSpec(hdr = HdrMode.KeepHdr), device, infos, undecodable = emptyMap()))
          .verdict

      val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
      reason.shouldBeInstanceOf<FilmstripError.ToolchainMissing>().message shouldContain "no $filter filter"
    }
  }

  @Test
  fun `a look that writes BT709 tags the untagged clips beside it`() {
    fun lowered(
      vararg clips: Clip,
      untagged: Set<MediaSource>,
    ): String =
      checkNotNull(
        FfmpegPlanner(
          toolchain(CATALOGUE_FILTERS + FILM_FILTERS),
          listOf(BuiltInEffectResolver(), FilterEffectResolver()),
        ).lower(
          Composition(listOf(Track(clips.toList()))),
          Ask(ExportSpec(heightPx = 720), device(), infos, undecodable = emptyMap()),
          untaggedSources = untagged,
        ).graph,
      ).filterGraph
    val look = listOf(Film(grain = 0f, halation = 0.5f, seed = 7))
    val tags = bt709Tags().render()

    val beside = lowered(Clip(landscape), Clip(portrait, effects = look), untagged = setOf(landscape, portrait))
    Regex(Regex.escape(tags)).findAll(beside).count() shouldBe 3

    val tagged = lowered(Clip(landscape), Clip(portrait, effects = look), untagged = emptySet())
    Regex(Regex.escape(tags)).findAll(tagged).count() shouldBe 1

    val plain = lowered(Clip(landscape), Clip(portrait), untagged = setOf(landscape, portrait))
    plain shouldNotContain tags
  }

  private fun fadedClip(source: MediaSource) =
    Clip(
      source,
      transitionOut = Transition(TransitionKind.FadeThrough(ArgbColor(0xFFE02020.toInt())), 400.milliseconds),
    )
}
