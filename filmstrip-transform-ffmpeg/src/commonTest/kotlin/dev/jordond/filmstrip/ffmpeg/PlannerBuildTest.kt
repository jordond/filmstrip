package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterCrop
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlaneLanes
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.filters.FilterEffectResolver
import dev.jordond.filmstrip.effects.filters.crt.Crt
import dev.jordond.filmstrip.effects.filters.film.Film
import dev.jordond.filmstrip.effects.filters.glitch.Glitch
import dev.jordond.filmstrip.effects.filters.lut.CubeLut
import dev.jordond.filmstrip.effects.filters.lut.Lut
import dev.jordond.filmstrip.effects.filters.nightvision.NightVision
import dev.jordond.filmstrip.effects.filters.vhs.Vhs
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegParity
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegPlanner
import dev.jordond.filmstrip.ffmpeg.internal.lowering.filterNames
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

/**
 * Plans made against what the ffmpeg build can do: an effect refused by name when a filter is missing, the
 * codec an export falls back to, and the parity a plan reports.
 */
class PlannerBuildTest : PlannerCase() {
  // Without convolution there is nothing to lower a blurred fill onto, and emitting the graph anyway
  // would hand ffmpeg a filter it does not have.
  @Test
  fun `refuses a blurred fill on a build with no convolution`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape), Clip(portrait)))), fill = Fill.Blurred())

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(), infos)).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeInstanceOf<FilmstripError.ToolchainMissing>().message shouldContain "convolution"
  }

  // Each of these is a filter Vhs lowers, read one at a time so a name missing from the check fails on its own.
  @Test
  fun `refuses a film by name on a build missing any filter it lowers`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))), listOf(Film()))
    val named = FILM_FILTERS + TONE_MAPPING
    val spec = ExportSpec(heightPx = 720)
    val resolvers = listOf(BuiltInEffectResolver(), FilterEffectResolver())

    FfmpegPlanner(toolchain(named), resolvers).lower(composition, Ask(spec, device(), infos)).graph.shouldNotBeNull()

    FILM_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(toolchain(named - filter), resolvers).lower(composition, Ask(spec, device(), infos)).verdict
      withClue(filter) {
        val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
        val unsupported = reason.shouldBeInstanceOf<FilmstripError.UnsupportedEffect>()
        unsupported.specId shouldBe Film.ID
        unsupported.message shouldContain filter
      }
    }
  }

  @Test
  fun `refuses a crt by name on a build missing any filter it lowers`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))), listOf(Crt()))
    val named = CRT_FILTERS + TONE_MAPPING
    val spec = ExportSpec(heightPx = 720)
    val resolvers = listOf(BuiltInEffectResolver(), FilterEffectResolver())

    FfmpegPlanner(toolchain(named), resolvers).lower(composition, Ask(spec, device(), infos)).graph.shouldNotBeNull()

    CRT_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(toolchain(named - filter), resolvers).lower(composition, Ask(spec, device(), infos)).verdict
      withClue(filter) {
        val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
        val unsupported = reason.shouldBeInstanceOf<FilmstripError.UnsupportedEffect>()
        unsupported.specId shouldBe Crt.ID
        unsupported.message shouldContain filter
      }
    }
  }

  @Test
  fun refusesALutByNameOnABuildMissingAnyFilterItLowers() {
    val table = CubeLut.parse("LUT_3D_SIZE 2\n" + "0.5 0.25 0.75\n".repeat(8))
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))), listOf(Lut(table)))
    val named = LUT_FILTERS + TONE_MAPPING
    val spec = ExportSpec(heightPx = 720)
    val resolvers = listOf(BuiltInEffectResolver(), FilterEffectResolver())

    FfmpegPlanner(toolchain(named), resolvers).lower(composition, Ask(spec, device(), infos)).graph.shouldNotBeNull()

    LUT_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(toolchain(named - filter), resolvers).lower(composition, Ask(spec, device(), infos)).verdict
      withClue(filter) {
        val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
        val unsupported = reason.shouldBeInstanceOf<FilmstripError.UnsupportedEffect>()
        unsupported.specId shouldBe Lut.ID
        unsupported.message shouldContain filter
      }
    }
  }

  @Test
  fun `refuses a night vision by name on a build missing any filter it lowers`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))), listOf(NightVision()))
    val named = NIGHT_VISION_FILTERS + TONE_MAPPING
    val spec = ExportSpec(heightPx = 720)
    val resolvers = listOf(BuiltInEffectResolver(), FilterEffectResolver())

    FfmpegPlanner(toolchain(named), resolvers).lower(composition, Ask(spec, device(), infos)).graph.shouldNotBeNull()

    NIGHT_VISION_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(toolchain(named - filter), resolvers).lower(composition, Ask(spec, device(), infos)).verdict
      withClue(filter) {
        val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
        val unsupported = reason.shouldBeInstanceOf<FilmstripError.UnsupportedEffect>()
        unsupported.specId shouldBe NightVision.ID
        unsupported.message shouldContain filter
      }
    }
  }

  @Test
  fun `refuses a vhs by name on a build missing any filter it lowers`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))), listOf(Vhs()))
    val named = VHS_FILTERS + TONE_MAPPING
    val spec = ExportSpec(heightPx = 720)
    val resolvers = listOf(BuiltInEffectResolver(), FilterEffectResolver())

    FfmpegPlanner(toolchain(named), resolvers).lower(composition, Ask(spec, device(), infos)).graph.shouldNotBeNull()

    VHS_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(toolchain(named - filter), resolvers).lower(composition, Ask(spec, device(), infos)).verdict
      withClue(filter) {
        val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
        val unsupported = reason.shouldBeInstanceOf<FilmstripError.UnsupportedEffect>()
        unsupported.specId shouldBe Vhs.ID
        unsupported.message shouldContain filter
      }
    }
  }

  @Test
  fun `refuses a glitch by name on a build missing any filter it lowers`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))), listOf(Glitch()))
    val named = GLITCH_FILTERS + TONE_MAPPING
    val spec = ExportSpec(heightPx = 720)
    val resolvers = listOf(BuiltInEffectResolver(), FilterEffectResolver())

    FfmpegPlanner(toolchain(named), resolvers).lower(composition, Ask(spec, device(), infos)).graph.shouldNotBeNull()

    GLITCH_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(toolchain(named - filter), resolvers).lower(composition, Ask(spec, device(), infos)).verdict
      withClue(filter) {
        val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
        val unsupported = reason.shouldBeInstanceOf<FilmstripError.UnsupportedEffect>()
        unsupported.specId shouldBe Glitch.ID
        unsupported.message shouldContain filter
      }
    }
  }

  @Test
  fun `names every filter a fragment leaves to the backend`() {
    val branched =
      FilterFragment(
        readsCompositionClock = true,
        branches = listOf(FilterBranch(listOf(FilterBranch.INPUT), emptyList(), listOf("a", "b"))),
      )
    val cropped = FilterFragment(crop = FilterCrop("1", "1"))
    val lanes = FilterFragment(chain = listOf(FilterNode(PlaneLanes.NAME)))
    val clocked = FilterFragment(chain = listOf(FilterNode("geq")), readsCompositionClock = true)

    branched.filterNames() shouldBe setOf("split", "setpts")
    clocked.filterNames() shouldBe setOf("geq", "setpts")
    cropped.filterNames() shouldBe setOf("split", "crop", "overlay")
    lanes.filterNames() shouldBe setOf("format", "extractplanes", "mergeplanes")
  }

  // heightPx forces a re-encode rather than the stream copy an untouched clip would take,
  // since a copy never reaches the filter graph at all.
  @Test
  fun `lowers a blurred fill once the build has convolution`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape), Clip(portrait)))), fill = Fill.Blurred())

    val graph = capableGraph(composition, ExportSpec(heightPx = 720), toolchain(TONE_MAPPING + BLUR_FILTERS))

    graph shouldContain "convolution="
  }

  // colorchannelmixer is only reached once dim actually darkens something, so a build that has
  // the blur filters but not it is refused only for the fill that would need it, not every blurred one.
  @Test
  fun `refuses a dimmed blurred fill on a build with no colorchannelmixer`() {
    val composition =
      Composition(listOf(Track(listOf(Clip(landscape), Clip(portrait)))), fill = Fill.Blurred(dim = 0.5f))

    val verdict =
      planner(toolchain(CATALOGUE_FILTERS + BLUR_FILTERS))
        .lower(composition, Ask(ExportSpec(), device(), infos))
        .verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeInstanceOf<FilmstripError.ToolchainMissing>().message shouldContain "colorchannelmixer"
  }

  // Crop leaves no bars for a blurred fill to show through, so the missing filter never matters
  // and the build is not refused for a capability it never needed.
  @Test
  fun `does not refuse a blurred fill that fit never shows`() {
    val composition =
      Composition(
        listOf(Track(listOf(Clip(landscape, effects = listOf(Scale(360, fit = Fit.Crop)))))),
        fill = Fill.Blurred(),
      )

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(), infos)).verdict

    verdict.shouldBeInstanceOf<Verdict.Capable>()
  }

  // This backend reports its own parity: Scale, TextOverlay, GaussianBlur and Vignette are not Exact here.
  @Test
  fun `reports its own parity and not the mobile table`() {
    FfmpegParity.of(EffectIds.SCALE) shouldBe EffectParity.Approximate
    FfmpegParity.of(EffectIds.ROTATE) shouldBe EffectParity.Exact
    FfmpegParity.of(EffectIds.BRIGHTNESS) shouldBe EffectParity.Exact
    FfmpegParity.of(EffectIds.TEXT_OVERLAY) shouldBe EffectParity.Approximate
    FfmpegParity.of(EffectIds.GAUSSIAN_BLUR) shouldBe EffectParity.Approximate
    FfmpegParity.of(EffectIds.VIGNETTE) shouldBe EffectParity.Approximate
    FfmpegParity.noteFor(EffectIds.GAUSSIAN_BLUR).shouldNotBeNull()
    FfmpegParity.noteFor(EffectIds.VIGNETTE).shouldNotBeNull()
  }

  // Every color matrix lowers to a table ffmpeg evaluates exactly, whether it is the per-channel
  // one or the file, so none of them is the approximation Scale is.
  @Test
  fun `reports every color matrix as exact`() {
    listOf(
      EffectIds.RGB_ADJUSTMENT,
      EffectIds.CONTRAST,
      EffectIds.SATURATION,
      EffectIds.HUE_ROTATE,
      EffectIds.SEPIA,
      EffectIds.INVERT,
      EffectIds.COLOR_MATRIX,
    ).forEach { FfmpegParity.of(it) shouldBe EffectParity.Exact }
  }

  @Test
  fun `carries the weakest parity onto the plan`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape, effects = listOf(Scale(360)))))))

    capablePlan(composition, ExportSpec()).parity shouldBe EffectParity.Approximate
  }

  // Rotate is exact here and Scale is not, so a plan that took the strongest parity would read exact.
  @Test
  fun `an exact effect beside an approximate one plans approximate`() {
    val effects = listOf(Rotate(90), Scale(360))
    val composition = Composition(listOf(Track(listOf(Clip(landscape, effects = effects)))))

    capablePlan(composition, ExportSpec()).parity shouldBe EffectParity.Approximate
  }

  // Encoder availability gates the codec, so an Hevc request is not echoed back when libx265 is
  // absent and the plan never names a codec the encode would fail to open.
  @Test
  fun `an unavailable codec falls back to h264 and reports it`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))

    val verdict = planner().lower(composition, Ask(ExportSpec(videoCodec = VideoCodec.Hevc), device(), infos)).verdict

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    degraded.plan.output.videoCodec shouldBe VideoCodec.H264
    degraded.adjustments.single().kind shouldBe AdjustmentKind.CodecFallback
  }

  // Vp9 is not on the ladder Auto walks, so it is only ever reached by asking for it, and only on a
  // build that carries libvpx.
  @Test
  fun `plans VP9 when the build has an encoder for it`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))
    val device = device(listOf(VideoCodec.H264, VideoCodec.Vp9))

    val lowering = planner().lower(composition, Ask(ExportSpec(videoCodec = VideoCodec.Vp9), device, infos))

    lowering.verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.videoCodec shouldBe VideoCodec.Vp9
    lowering.graph!!.videoEncoder shouldBe "libvpx-vp9"
  }

  // A build without libvpx has no Vp9 entry to resolve, so the request falls back the same way an
  // unavailable Hevc does rather than being silently downgraded.
  @Test
  fun `a codec this build cannot encode falls back to h264 and reports it`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))

    val verdict = planner().lower(composition, Ask(ExportSpec(videoCodec = VideoCodec.Vp9), device(), infos)).verdict

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    degraded.plan.output.videoCodec shouldBe VideoCodec.H264
    degraded.adjustments.single().kind shouldBe AdjustmentKind.CodecFallback
  }

  // Proves this backend's own registered ladder, [H264, Hevc], not a copy of it: a build with
  // only libx265 has to fall through H264 to reach it, so Auto resolving to Hevc here means the
  // real CODEC_LADDER the planner and the capability probe share is still ordered that way.
  @Test
  fun `auto walks this backend's own ladder to the encoder that is actually there`() {
    // A codec this backend cannot stream-copy, so the ladder is what has to answer rather than
    // a copy carrying the source's own codec straight across.
    val source = MediaSource.of("/clips/mpeg2.mp4")
    val composition = Composition(listOf(Track(listOf(Clip(source)))))
    val sourceInfos = infos + (source to info(Size(1920, 1080), 4_000.milliseconds, codec = "mpeg2video"))

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(listOf(VideoCodec.Hevc)), sourceInfos)).verdict

    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.videoCodec shouldBe VideoCodec.Hevc
  }

  @Test
  fun `a build with no video encoder at all is refused`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(emptyList()), infos)).verdict

    verdict
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .single()
      .shouldBeInstanceOf<FilmstripError.NoEncoder>()
  }
}
