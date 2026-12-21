package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.codec.AudioCodec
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
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegParity
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegPlanner
import dev.jordond.filmstrip.ffmpeg.internal.audioEncoders
import dev.jordond.filmstrip.ffmpeg.internal.lowering.filterNames
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.encode.OPUS_SAMPLE_RATE
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class PlannerBuildTest : PlannerCase() {
  @Test
  fun `refuses a blurred fill on a build with no convolution`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape), Clip(portrait)))), fill = Fill.Blurred())

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeInstanceOf<FilmstripError.ToolchainMissing>().message shouldContain "convolution"
  }

  @Test
  fun `refuses a film by name on a build missing any filter it lowers`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))), listOf(Film()))
    val named = FILM_FILTERS + TONE_MAPPING
    val spec = ExportSpec(heightPx = 720)
    val resolvers = listOf(BuiltInEffectResolver(), FilterEffectResolver())

    FfmpegPlanner(
      toolchain(named),
      resolvers,
    ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).graph.shouldNotBeNull()

    FILM_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(
          toolchain(named - filter),
          resolvers,
        ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).verdict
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

    FfmpegPlanner(
      toolchain(named),
      resolvers,
    ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).graph.shouldNotBeNull()

    CRT_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(
          toolchain(named - filter),
          resolvers,
        ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).verdict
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

    FfmpegPlanner(
      toolchain(named),
      resolvers,
    ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).graph.shouldNotBeNull()

    LUT_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(
          toolchain(named - filter),
          resolvers,
        ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).verdict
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

    FfmpegPlanner(
      toolchain(named),
      resolvers,
    ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).graph.shouldNotBeNull()

    NIGHT_VISION_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(
          toolchain(named - filter),
          resolvers,
        ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).verdict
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

    FfmpegPlanner(
      toolchain(named),
      resolvers,
    ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).graph.shouldNotBeNull()

    VHS_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(
          toolchain(named - filter),
          resolvers,
        ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).verdict
      withClue(filter) {
        val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
        val unsupported = reason.shouldBeInstanceOf<FilmstripError.UnsupportedEffect>()
        unsupported.specId shouldBe Vhs.ID
        unsupported.message shouldContain filter
      }
    }
  }

  @Test
  fun `a build that cannot carry motion draws a vhs sharp and names it`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))), listOf(Vhs()))
    val spec = ExportSpec(heightPx = 720)
    val resolvers = listOf(BuiltInEffectResolver(), FilterEffectResolver())
    val named = toolchain(VHS_FILTERS + TONE_MAPPING)
    val bare =
      Toolchain(
        ffmpeg = named.ffmpeg,
        ffprobe = named.ffprobe,
        version = named.version,
        filters = named.filters,
        encoders = named.encoders,
        inputProtocols = setOf("file"),
      )

    val lowered =
      FfmpegPlanner(
        bare,
        resolvers,
      ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap()))

    lowered.graph.shouldNotBeNull().filterGraph shouldNotContain "motion-opens"
    lowered.verdict
      .shouldBeInstanceOf<Verdict.Degraded>()
      .adjustments
      .filter { it.kind == AdjustmentKind.EffectApproximated }
      .map { it.requested } shouldBe listOf(Vhs.ID.value)
    FfmpegPlanner(named, resolvers)
      .lower(composition, Ask(spec, device(), infos, undecodable = emptyMap()))
      .graph
      .shouldNotBeNull()
      .filterGraph shouldContain "motion-opens"
  }

  @Test
  fun `refuses a glitch by name on a build missing any filter it lowers`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))), listOf(Glitch()))
    val named = GLITCH_FILTERS + TONE_MAPPING
    val spec = ExportSpec(heightPx = 720)
    val resolvers = listOf(BuiltInEffectResolver(), FilterEffectResolver())

    FfmpegPlanner(
      toolchain(named),
      resolvers,
    ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).graph.shouldNotBeNull()

    GLITCH_FILTERS.forEach { filter ->
      val verdict =
        FfmpegPlanner(
          toolchain(named - filter),
          resolvers,
        ).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).verdict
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

  @Test
  fun `lowers a blurred fill once the build has convolution`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape), Clip(portrait)))), fill = Fill.Blurred())

    val graph = capableGraph(composition, ExportSpec(heightPx = 720), toolchain(TONE_MAPPING + BLUR_FILTERS))

    graph shouldContain "convolution="
  }

  @Test
  fun `refuses a dimmed blurred fill on a build with no colorchannelmixer`() {
    val composition =
      Composition(listOf(Track(listOf(Clip(landscape), Clip(portrait)))), fill = Fill.Blurred(dim = 0.5f))

    val verdict =
      planner(toolchain(CATALOGUE_FILTERS + BLUR_FILTERS))
        .lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap()))
        .verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeInstanceOf<FilmstripError.ToolchainMissing>().message shouldContain "colorchannelmixer"
  }

  @Test
  fun `does not refuse a blurred fill that fit never shows`() {
    val composition =
      Composition(
        listOf(Track(listOf(Clip(landscape, effects = listOf(Scale(360, fit = Fit.Crop)))))),
        fill = Fill.Blurred(),
      )

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).verdict

    verdict.shouldBeInstanceOf<Verdict.Capable>()
  }

  @Test
  fun `reports its own parity and not the mobile table`() {
    FfmpegParity.of(EffectIds.SCALE) shouldBe EffectParity.Approximate
    FfmpegParity.of(EffectIds.ROTATE) shouldBe EffectParity.Exact
    FfmpegParity.of(EffectIds.KEN_BURNS) shouldBe EffectParity.Exact
    FfmpegParity.of(EffectIds.BRIGHTNESS) shouldBe EffectParity.Exact
    FfmpegParity.of(EffectIds.TEXT_OVERLAY) shouldBe EffectParity.Approximate
    FfmpegParity.of(EffectIds.GAUSSIAN_BLUR) shouldBe EffectParity.Approximate
    FfmpegParity.of(EffectIds.VIGNETTE) shouldBe EffectParity.Approximate
    FfmpegParity.noteFor(EffectIds.GAUSSIAN_BLUR).shouldNotBeNull()
    FfmpegParity.noteFor(EffectIds.VIGNETTE).shouldNotBeNull()
  }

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

  @Test
  fun `an exact effect beside an approximate one plans approximate`() {
    val effects = listOf(Rotate(90), Scale(360))
    val composition = Composition(listOf(Track(listOf(Clip(landscape, effects = effects)))))

    capablePlan(composition, ExportSpec()).parity shouldBe EffectParity.Approximate
  }

  @Test
  fun `an unavailable codec falls back to h264 and reports it`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))

    val verdict =
      planner()
        .lower(
          composition,
          Ask(ExportSpec(videoCodec = VideoCodec.Hevc), device(), infos, undecodable = emptyMap()),
        ).verdict

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    degraded.plan.output.videoCodec shouldBe VideoCodec.H264
    degraded.adjustments.single().kind shouldBe AdjustmentKind.CodecFallback
  }

  @Test
  fun `plans VP9 when the build has an encoder for it`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))
    val device = device(listOf(VideoCodec.H264, VideoCodec.Vp9))

    val lowering =
      planner().lower(
        composition,
        Ask(ExportSpec(videoCodec = VideoCodec.Vp9), device, infos, undecodable = emptyMap()),
      )

    lowering.verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.videoCodec shouldBe VideoCodec.Vp9
    lowering.graph!!.videoEncoder shouldBe "libvpx-vp9"
  }

  @Test
  fun `plans VP8 into webm with opus when none is asked`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))
    val device = device(listOf(VideoCodec.H264, VideoCodec.Vp8), audio = listOf(AudioCodec.Aac, AudioCodec.Opus))

    val lowering =
      planner().lower(
        composition,
        Ask(ExportSpec(videoCodec = VideoCodec.Vp8), device, infos, undecodable = emptyMap()),
      )

    val plan = planOf(lowering.verdict)
    plan.output.videoCodec shouldBe VideoCodec.Vp8
    plan.output.container shouldBe Container.WebM
    plan.output.audioCodec shouldBe AudioCodec.Opus
    lowering.graph!!.videoEncoder shouldBe "libvpx"
  }

  @Test
  fun `a source that is already AV1 is matched and written into mp4`() {
    val source = MediaSource.ofPath("/clips/av1.mp4")
    val composition = Composition(listOf(Track(listOf(Clip(source)))))
    val sourceInfos = infos + (source to info(Size(1920, 1080), 4_000.milliseconds, codec = "av01"))
    val device = device(listOf(VideoCodec.H264, VideoCodec.Av1), audio = listOf(AudioCodec.Aac, AudioCodec.Opus))

    val lowering =
      planner().lower(
        composition,
        Ask(
          ExportSpec(videoCodec = VideoCodec.MatchSource, heightPx = 720),
          device,
          sourceInfos,
          undecodable = emptyMap(),
        ),
      )

    val plan = planOf(lowering.verdict)
    plan.output.videoCodec shouldBe VideoCodec.Av1
    plan.output.container shouldBe Container.Mp4
    lowering.graph!!.videoEncoder shouldBe "libsvtav1"
  }

  @Test
  fun `AV1 asked for a kept HDR grade falls back to HEVC and reports it`() {
    val composition = Composition(listOf(Track(listOf(Clip(graded)))))
    val device =
      device(listOf(VideoCodec.H264, VideoCodec.Hevc, VideoCodec.Av1), supportsHdrEncoding = true)

    val verdict =
      planner()
        .lower(
          composition,
          Ask(
            ExportSpec(videoCodec = VideoCodec.Av1, hdr = HdrMode.KeepHdr, heightPx = 720),
            device,
            infos,
            undecodable = emptyMap(),
          ),
        ).verdict

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    degraded.plan.output.videoCodec shouldBe VideoCodec.Hevc
    degraded.adjustments.map { it.kind } shouldContain AdjustmentKind.CodecFallback
  }

  @Test
  fun `a webm asked with no codec picks VP9, and AV1 when the build has no VP9`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))
    val audio = listOf(AudioCodec.Aac, AudioCodec.Opus)
    val spec = ExportSpec(container = Container.WebM)

    val both = device(listOf(VideoCodec.H264, VideoCodec.Vp9, VideoCodec.Av1, VideoCodec.Vp8), audio = audio)
    val noVp9 = device(listOf(VideoCodec.H264, VideoCodec.Av1, VideoCodec.Vp8), audio = audio)

    planOf(
      planner().lower(composition, Ask(spec, both, infos, undecodable = emptyMap())).verdict,
    ).output.videoCodec shouldBe
      VideoCodec.Vp9
    planOf(
      planner().lower(composition, Ask(spec, noVp9, infos, undecodable = emptyMap())).verdict,
    ).output.videoCodec shouldBe
      VideoCodec.Av1
  }

  @Test
  fun `a codec this build cannot encode falls back to h264 and reports it`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))

    val verdict =
      planner()
        .lower(
          composition,
          Ask(ExportSpec(videoCodec = VideoCodec.Vp9), device(), infos, undecodable = emptyMap()),
        ).verdict

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    degraded.plan.output.videoCodec shouldBe VideoCodec.H264
    degraded.adjustments.single().kind shouldBe AdjustmentKind.CodecFallback
  }

  @Test
  fun `auto walks this backend's own ladder to the encoder that is actually there`() {
    val source = MediaSource.ofPath("/clips/mpeg2.mp4")
    val composition = Composition(listOf(Track(listOf(Clip(source)))))
    val sourceInfos = infos + (source to info(Size(1920, 1080), 4_000.milliseconds, codec = "mpeg2video"))

    val verdict =
      planner()
        .lower(
          composition,
          Ask(ExportSpec(), device(listOf(VideoCodec.Hevc)), sourceInfos, undecodable = emptyMap()),
        ).verdict

    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.videoCodec shouldBe VideoCodec.Hevc
  }

  @Test
  fun `a build with no video encoder at all is refused`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))

    val verdict =
      planner()
        .lower(
          composition,
          Ask(ExportSpec(), device(emptyList()), infos, undecodable = emptyMap()),
        ).verdict

    verdict
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .single()
      .shouldBeInstanceOf<FilmstripError.NoEncoder>()
  }

  private fun planOf(verdict: Verdict): ExportPlan =
    when (verdict) {
      is Verdict.Capable -> verdict.plan
      is Verdict.Degraded -> verdict.plan
      is Verdict.Incapable -> error("the plan was refused: ${verdict.reasons.map { it.message }}")
    }

  private fun device(
    codecs: List<VideoCodec>,
    audio: List<AudioCodec>,
    supportsHdrEncoding: Boolean = false,
  ): DeviceCapabilities =
    with(device(codecs, supportsHdrEncoding)) {
      DeviceCapabilities(
        video = video,
        audio = audio.map { AudioEncoderCapability(it, listOf(44_100, 48_000), 8) },
        supportsHdrEncoding = supportsHdrEncoding,
        concurrentSessionBudget = null,
      )
    }

  @Test
  fun `opus from a 24 kilohertz source plans the shared opus rate`() {
    val source = MediaSource.ofPath("/clips/narrow.mp4")
    val track =
      AudioTrackInfo(AudioTrackId(1), trackCodecOf("mp4a"), 24_000, 2, null, language = null, isDefault = true)
    val sourceInfos =
      infos +
        (
          source to
            info(Size(1920, 1080), 4_000.milliseconds).let { MediaInfo(it.duration, it.video, listOf(track), true) }
        )
    val base = toolchain()
    val toolchain = Toolchain(base.ffmpeg, base.ffprobe, base.version, base.filters, base.encoders + "libopus")
    val device = device().let { DeviceCapabilities(it.video, toolchain.audioEncoders(), false, null) }
    val composition = Composition(listOf(Track(listOf(Clip(source)))))

    val verdict =
      planner(
        toolchain,
      ).lower(
        composition,
        Ask(ExportSpec(audioCodec = AudioCodec.Opus), device, sourceInfos, undecodable = emptyMap()),
      ).verdict

    val output = verdict.shouldBeInstanceOf<Verdict.Capable>().plan.output
    output.audioFormat.shouldNotBeNull().sampleRate shouldBe OPUS_SAMPLE_RATE
  }
}
