package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.audio.AudioEffectResolution
import dev.jordond.filmstrip.audio.AudioEffectResolver
import dev.jordond.filmstrip.audio.PlatformAudioEffect
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.color.Contrast
import dev.jordond.filmstrip.effects.color.Sepia
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.toColumnMajor4x4
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.Flip
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.FlipAxis
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.test.TimelineBursts
import dev.jordond.filmstrip.transform.internal.encode.OPUS_SAMPLE_RATE
import dev.jordond.filmstrip.transform.internal.geometry.frameAfter
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.negotiation.LAYER_LOOPING_PENDING
import dev.jordond.filmstrip.transform.internal.negotiation.LAYER_TRANSITIONS_PENDING
import dev.jordond.filmstrip.webcodecs.internal.BROWSER_OPUS_ENCODER
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportEngine
import dev.jordond.filmstrip.webcodecs.internal.BrowserPlanner
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldNotBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class BrowserPlannerTest : BrowserPlannerCase() {
  @Test
  fun audioEffectsReachTheRenderAtBothScopes() {
    val bursts =
      AudioEffectResolver { spec, _ ->
        (spec as? TimelineBursts)?.let { AudioEffectResolution.Resolved(PlatformAudioEffect(it::newKernel)) }
      }
    val hosting = BrowserPlanner(listOf(BuiltInEffectResolver()), listOf(bursts))
    val clip = Clip(source("heard"), audioEffects = listOf(TimelineBursts(0.5f)))
    val composition = Composition(listOf(Track(listOf(clip))), audioEffects = listOf(TimelineBursts(0.25f)))
    val heard =
      AudioTrackInfo(AudioTrackId(1), trackCodecOf("mp4a"), 48_000, 2, null, language = null, isDefault = true)
    val spec = ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.Aac)
    val ask =
      Ask(
        spec,
        device(VideoCodec.H264, VideoCodec.Vp9),
        mapOf(clip.source to info(audio = heard)),
        undecodable = emptyMap(),
      )

    val render = hosting.lower(composition, ask).graph.shouldNotBeNull()

    render.audioTracks
      .single()
      .clips
      .single()
      .audioEffects
      .map { it.specId } shouldBe listOf(TimelineBursts.ID)
    render.mixAudioEffects.map { it.specId } shouldBe listOf(TimelineBursts.ID)
  }

  private fun infosOf(composition: Composition): Map<MediaSource, MediaInfo> =
    composition.clips.map { it.source to info() }.toMap()

  @Test
  fun emptyCompositionIsIncapable() {
    val verdict = lower(Composition(tracks = emptyList())).verdict
    verdict.shouldBeInstanceOf<Verdict.Incapable>()
  }

  @Test
  fun audioIsAllowedWhetherKeptOrRemoved() {
    val spec = ExportSpec(videoCodec = VideoCodec.H264)
    val withAudio = Composition(tracks = listOf(Track(listOf(Clip(source("a"))))), audio = AudioSpec.Keep)
    lower(withAudio, spec).verdict.shouldBeInstanceOf<Verdict.Capable>()

    val withoutAudio = Composition(tracks = listOf(Track(listOf(Clip(source("a"))))), audio = AudioSpec.Remove)
    lower(withoutAudio, spec).verdict.shouldBeInstanceOf<Verdict.Capable>()
  }

  @Test
  fun audioNonePassesEvenWithAudioSpec() {
    val composition = Composition(tracks = listOf(Track(listOf(Clip(source("a"))))), audio = AudioSpec.Keep)
    val spec = ExportSpec(audioCodec = AudioCodec.None)
    lower(composition, spec).verdict.shouldBeInstanceOf<Verdict.Capable>()
  }

  @Test
  fun pathSourceIsUnreadable() {
    val composition = Composition(tracks = listOf(Track(listOf(Clip(MediaSource.Path("/tmp/clip.mp4"))))))
    val verdict = lower(composition, infos = emptyMap()).verdict
    verdict.shouldBeInstanceOf<Verdict.Incapable>()
    verdict.reasons.any { it is FilmstripError.SourceUnreadable } shouldBe true
  }

  @Test
  fun rotatedSourceIsPlanned() {
    val clip = Clip(source("a"))
    for (rotation in listOf(90, 180, 270)) {
      val lowered = lower(compositionOf(listOf(clip)), infos = mapOf(clip.source to info(rotation = rotation)))
      lowered.verdict.shouldNotBeInstanceOf<Verdict.Incapable>()
    }
  }

  @Test
  fun stillIsPlanned() {
    val still = MediaSource.Image(ImageSource.ofPath("/photos/one.png"), 3_000.milliseconds)
    val verdict = lower(compositionOf(listOf(Clip(still)))).verdict

    verdict.shouldNotBeInstanceOf<Verdict.Incapable>()
  }

  @Test
  fun stillOnAnAudioTrackIsPlanned() {
    val still = MediaSource.Image(ImageSource.ofPath("/photos/one.png"), 3_000.milliseconds)
    val composition =
      Composition(
        tracks =
          listOf(
            Track(listOf(Clip(source("a")))),
            Track(clips = listOf(Clip(still)), content = TrackContent.Audio),
          ),
        audio = AudioSpec.Remove,
      )

    val infos = mapOf(source("a") to info(), still to info())
    val verdict = lower(composition, infos = infos).verdict
    withClue(verdict.toString() + (verdict as? Verdict.Incapable)?.reasons?.map { it.message }) {
      verdict.shouldNotBeInstanceOf<Verdict.Incapable>()
    }
  }

  @Test
  fun oddSizeIsEvenedAndReported() {
    val clip = Clip(source("a"))
    val verdict = lower(compositionOf(listOf(clip)), infos = mapOf(clip.source to info(1921, 1081))).verdict
    verdict.shouldBeInstanceOf<Verdict.Degraded>()
    verdict.plan.output.size shouldBe Size(1920, 1080)
    verdict.adjustments.any { it.kind == AdjustmentKind.ResolutionClamped } shouldBe true
  }

  @Test
  fun portraitOutputKeepsItsPortraitSize() {
    val clip = Clip(source("a"))
    val verdict = lower(compositionOf(listOf(clip)), infos = mapOf(clip.source to info(1080, 1920))).verdict

    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.size shouldBe Size(1080, 1920)
  }

  @Test
  fun heightScalesOutput() {
    val verdict = lower(compositionOf(listOf(Clip(source("a")))), spec = videoSpec(heightPx = 360)).verdict
    verdict.shouldBeInstanceOf<Verdict.Capable>()
    verdict.plan.output.size shouldBe Size(640, 360)
  }

  @Test
  fun panIsExactAndKeepsTheFrameSize() {
    val pan = KenBurns(NormalizedRect.Full, NormalizedRect(0.2f, 0.2f, 0.8f, 0.8f))
    val clip = Clip(source("a"), effects = listOf(pan))

    val verdict = lower(compositionOf(listOf(clip))).verdict

    verdict.shouldBeInstanceOf<Verdict.Capable>()
    verdict.plan.parity shouldBe EffectParity.Exact
    verdict.plan.output.size shouldBe frameAfter(pan, info().video.shouldNotBeNull().displaySize)
  }

  @Test
  fun unsupportedEffectRefusesWithFallback() {
    val composition =
      compositionOf(
        listOf(Clip(source("a"))),
        effects = listOf(ImageOverlay(ImageSource.ofPath("/overlay.png"), Corner.TopEnd)),
      )
    val verdict = lower(composition).verdict
    verdict.shouldBeInstanceOf<Verdict.Incapable>()
    verdict.reasons.any { it is FilmstripError.UnsupportedEffect } shouldBe true
    val fallback = verdict.withoutUnsupported.shouldNotBeNull()
    fallback.plan.effectOrder shouldBe emptyList()
  }

  @Test
  fun anyRotateAngleIsExact() {
    val turn = Rotate(30)
    val verdict = lower(compositionOf(listOf(Clip(source("a"))), effects = listOf(turn))).verdict

    verdict.shouldBeInstanceOf<Verdict.Capable>()
    verdict.plan.parity shouldBe EffectParity.Exact
    verdict.plan.output.size shouldBe frameAfter(turn, info().video.shouldNotBeNull().displaySize)
  }

  private val SMALL get() = mapOf(source("a") to info(width = 64, height = 36))

  @Test
  fun eightLevelsPlanAndANinthIsRefusedCountingACompositionTurn() {
    val clipTurns = (1..LEVELS_PER_CLIP).map { Rotate(it) }
    val composition = { turns: List<Rotate>, over: List<Rotate> ->
      compositionOf(listOf(Clip(source("a"), effects = turns)), effects = over)
    }

    val fits = lower(composition(clipTurns, emptyList()), infos = SMALL).verdict
    withClue("fits planned as $fits") { (fits is Verdict.Incapable) shouldBe false }
    val refused =
      lower(
        composition(clipTurns, listOf(Rotate(10))),
        infos = SMALL,
      ).verdict.shouldBeInstanceOf<Verdict.Incapable>()
    val reason = refused.reasons.filterIsInstance<FilmstripError.InvalidComposition>().single()
    reason.problem shouldBe CompositionProblem.BackendLimit
    ("builds 9 levels" in reason.message) shouldBe true
  }

  @Test
  fun rotateAndScaleAreExactAndSizeTheOutput() {
    val rotate = Rotate(90)
    val scale = Scale(640, Fit.Crop)
    val clip = Clip(source("a"), effects = listOf(rotate))
    val verdict = lower(compositionOf(listOf(clip), effects = listOf(scale))).verdict

    verdict.shouldBeInstanceOf<Verdict.Capable>()
    verdict.plan.parity shouldBe EffectParity.Exact
    verdict.plan.effectOrder.size shouldBe 2
    verdict.plan.output.size shouldBe frameAfter(scale, frameAfter(rotate, info().video.shouldNotBeNull().displaySize))
  }

  @Test
  fun supportedEffectsAreExact() {
    val effects: List<EffectSpec> =
      listOf(Crop(AspectRatio(4, 3), Fit.Crop), Flip(FlipAxis.Horizontal), Brightness(0.5f))
    val verdict = lower(compositionOf(listOf(Clip(source("a"))), effects = effects)).verdict
    verdict.shouldBeInstanceOf<Verdict.Capable>()
    verdict.plan.parity shouldBe EffectParity.Exact
    verdict.plan.effectOrder.size shouldBe 3
    val render = lower(compositionOf(listOf(Clip(source("a"))), effects = effects)).graph.shouldNotBeNull()
    val graded = render.clips.single().compositionColorMatrix
    withClue("the composition lowered to ${graded.toList()}") {
      graded.contentEquals(matrixOf(Brightness(0.5f))) shouldBe true
    }
  }

  @Test
  fun clipAndCompositionColorStayTwoMatrices() {
    val clip = Clip(source("a"), effects = listOf(Sepia(1f)))
    val composition = compositionOf(listOf(clip), effects = listOf(Contrast(1.5f)))

    val render = lower(composition).graph.shouldNotBeNull()
    val drawn = render.clips.single()

    assertMatrix(checkNotNull(colorMatrixOf(Sepia(1f))).toColumnMajor4x4(), drawn.colorMatrix, "the clip")
    assertMatrix(
      checkNotNull(colorMatrixOf(Contrast(1.5f))).toColumnMajor4x4(),
      drawn.compositionColorMatrix,
      "the composition",
    )
  }

  private fun assertMatrix(
    expected: FloatArray,
    lowered: FloatArray,
    what: String,
  ) {
    lowered.size shouldBe expected.size
    expected.indices.forEach { index ->
      withClue("$what lowered to ${lowered.toList()}, and the matrix it wrote is ${expected.toList()}") {
        lowered[index] shouldBe (expected[index] plusOrMinus MATRIX_TOLERANCE)
      }
    }
  }

  @Test
  fun colorLowersTheSameWayOnAKeptGradeAsOnAnSdrFrame() {
    val resolver = BuiltInEffectResolver()

    val graded =
      resolver
        .resolve(
          Sepia(),
          webCapabilities(),
          attributesOf(HdrTransfer.Pq),
        ).shouldBeInstanceOf<EffectResolution.Resolved>()
    val sdr =
      resolver.resolve(Sepia(), webCapabilities(), attributesOf(null)).shouldBeInstanceOf<EffectResolution.Resolved>()

    (
      graded.effect.pass.uniforms
        .getValue("uColorMatrix")
    ) shouldBe (
      sdr.effect.pass.uniforms
        .getValue("uColorMatrix")
    )
  }

  private fun webCapabilities(): RenderCapabilities =
    RenderCapabilities(
      api = RenderApi.WebGl,
      supportsFragmentShader = true,
      supportsComputeShader = false,
      supportsHdr = false,
      colorSpaces = setOf(ColorSpace.Bt709),
      maxTextureSize = 4096,
      features = emptySet(),
    )

  private fun attributesOf(transfer: HdrTransfer?): Attributes =
    Attributes(
      inputSize = Size(1920, 1080),
      outputSize = Size(1920, 1080),
      layoutSize = Size(1920, 1080),
      colorSpace = if (transfer == null) ColorSpace.Bt709 else ColorSpace.Bt2020,
      hdrTransfer = transfer,
      frameRate = FrameRate.of(30),
      span = TimeRange.of(Duration.ZERO, 1.minutes),
      opaque = NormalizedRect.Full,
      previewClock = null,
      storedSize = Size(1920, 1080),
    )

  @Test
  fun foreignColorUniformThatIsNotAMat4IsLeftOutOfTheFold() {
    val foreign = BrowserPlanner(listOf(ForeignPassResolver(), BuiltInEffectResolver()))
    val composition = compositionOf(listOf(Clip(source("a"), effects = listOf(Brightness(0.5f)))))

    val render =
      foreign
        .lower(
          composition,
          Ask(videoSpec(), device(VideoCodec.H264), infosOf(composition), undecodable = emptyMap()),
        ).graph
        .shouldNotBeNull()

    withClue("the clip lowered to ${render.clips.single().colorMatrix.toList()}") {
      (
        render.clips
          .single()
          .colorMatrix
          .contentEquals(matrixOf(Brightness(1f)))
      ) shouldBe true
    }
  }

  @Test
  fun compositionCropChangesTheTextureMatrix() {
    val effects: List<EffectSpec> = listOf(Crop(AspectRatio.Square, Fit.Crop))
    val composition = compositionOf(listOf(Clip(source("a"))), effects = effects)

    val render = lower(composition).graph.shouldNotBeNull()

    (
      render.clips
        .single()
        .matrix
        .at(Duration.ZERO)
        .contentEquals(IDENTITY_MATRIX)
    ) shouldBe false
  }

  @Test
  fun plansASecondVideoTrackAsALayer() {
    val layer = Clip(source("b"))
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(source("a")))), Track(listOf(layer))),
        audio = AudioSpec.Remove,
      )
    val lowering = lower(composition, infos = composition.tracks.flatMap { it.clips }.associate { it.source to info() })

    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    lowering.graph
      .shouldNotBeNull()
      .layers
      .single()
      .clips
      .single()
      .source shouldBe layer.source
  }

  @Test
  fun aLoopingLayerOfStillsIsRefusedForLooping() {
    val still = MediaSource.Image(ImageSource.ofPath("/photos/one.png"), 1_000.milliseconds)
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(source("a")))), Track(listOf(Clip(still)), looping = true)),
        audio = AudioSpec.Remove,
      )
    val infos =
      mapOf(
        source("a") to info(),
        still to imageMediaInfoOf(Size(640, 480), EXIF_ORIENTATION_NORMAL, "png", 1_000.milliseconds),
      )

    lower(composition, infos = infos)
      .verdict
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .single()
      .message shouldBe LAYER_LOOPING_PENDING
  }

  @Test
  fun aTransitionOnAStillLayerClipIsRefusedForTransitions() {
    val still = MediaSource.Image(ImageSource.ofPath("/photos/one.png"), 1_000.milliseconds)
    val dissolved = Clip(still).withTransitionIn(Transition(TransitionKind.Dissolve, 200.milliseconds))
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(source("a")))), Track(listOf(Clip(still), dissolved))),
        audio = AudioSpec.Remove,
      )
    val infos =
      mapOf(
        source("a") to info(),
        still to imageMediaInfoOf(Size(640, 480), EXIF_ORIENTATION_NORMAL, "png", 1_000.milliseconds),
      )

    lower(composition, infos = infos)
      .verdict
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .single()
      .message shouldBe LAYER_TRANSITIONS_PENDING
  }

  @Test
  fun opusPlansFortyEightKilohertzFromAFortyFourOneSource() {
    val spec = ExportSpec(audioCodec = AudioCodec.Opus)
    val lowering = audioExport(spec, listOf(BROWSER_OPUS_ENCODER), sampleRate = 44_100)

    val output =
      lowering.verdict
        .shouldBeInstanceOf<Verdict.Capable>()
        .plan.output
    output.audioCodec shouldBe AudioCodec.Opus
    output.audioFormat.shouldNotBeNull().sampleRate shouldBe OPUS_SAMPLE_RATE
  }

  @Test
  fun parityIsExactForSupportedAndNullForTheRest() {
    val prober = MediaProber { ProbeResult.Failure(FilmstripError.SourceUnreadable("", "unused by this test")) }
    val engine = BrowserExportEngine(ComponentRegistry.Builder().build(), prober)
    engine.parityOf(EffectIds.CROP) shouldBe EffectParity.Exact
    COLOR_IDS.forEach { id -> withClue(id) { engine.parityOf(id) shouldBe EffectParity.Exact } }
    engine.parityOf(EffectIds.ROTATE) shouldBe EffectParity.Exact
    engine.parityOf(EffectIds.SCALE) shouldBe EffectParity.Exact
    engine.parityOf(EffectIds.KEN_BURNS) shouldBe EffectParity.Exact
    engine.parityOf(EffectId("acme.filmgrain")).shouldBeNull()
  }

  private fun matrixOf(spec: EffectSpec): FloatArray = checkNotNull(colorMatrixOf(spec)).toColumnMajor4x4()

  private companion object {
    val IDENTITY_MATRIX = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    const val MATRIX_TOLERANCE = 1e-5f
    const val LEVELS_PER_CLIP = 9

    val COLOR_IDS =
      listOf(
        EffectIds.BRIGHTNESS,
        EffectIds.RGB_ADJUSTMENT,
        EffectIds.CONTRAST,
        EffectIds.SATURATION,
        EffectIds.HUE_ROTATE,
        EffectIds.SEPIA,
        EffectIds.INVERT,
        EffectIds.COLOR_MATRIX,
      )

    class ForeignPassResolver : EffectResolver {
      override fun resolve(
        spec: EffectSpec,
        capabilities: RenderCapabilities,
        attributes: Attributes,
      ): EffectResolution? {
        if (spec !is Brightness) return null

        return EffectResolution.Resolved(
          PlatformEffect(WebGlPass("foreign.grade", mapOf("uColorMatrix" to floatArrayOf(1f, 0f, 0f)))),
        )
      }
    }
  }
}
