package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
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
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.FlipAxis
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.test.TimelineBursts
import dev.jordond.filmstrip.transform.internal.geometry.frameAfter
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.resolve.stillUnsupportedMessage
import dev.jordond.filmstrip.webcodecs.internal.BROWSER_OPUS_ENCODER
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportEngine
import dev.jordond.filmstrip.webcodecs.internal.BrowserPlanner
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

// The browser planner, with fabricated probes. The lowering is pure, so none of these need
// mediabunny or a browser beyond what the runner already is.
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
    val ask = Ask(spec, device(VideoCodec.H264, VideoCodec.Vp9), mapOf(clip.source to info(audio = heard)))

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
  fun rotatedSourceIsRefused() {
    val clip = Clip(source("a"))
    val verdict = lower(compositionOf(listOf(clip)), infos = mapOf(clip.source to info(rotation = 90))).verdict
    verdict.shouldBeInstanceOf<Verdict.Incapable>()
    verdict.reasons.any { it.message.contains("rotation") } shouldBe true
  }

  // This backend draws its output by decoding a video track. A still is refused at plan time
  // rather than left to fail once an export or a preview actually tries to open it.
  @Test
  fun stillIsRefusedAtPlanTime() {
    val still = MediaSource.Image(ImageSource.of("/photos/one.png"), 3_000.milliseconds)
    val verdict = lower(compositionOf(listOf(Clip(still)))).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeInstanceOf<FilmstripError.SourceNotExportable>()
    reason.message shouldBe stillUnsupportedMessage("browser")
  }

  // The scan is over every track's clips, not just the primary one, so a still parked on a
  // secondary audio track is caught the same way as a still leading the timeline.
  @Test
  fun stillOnASecondaryTrackIsRefusedAtPlanTime() {
    val still = MediaSource.Image(ImageSource.of("/photos/one.png"), 3_000.milliseconds)
    val composition =
      Composition(
        tracks =
          listOf(
            Track(listOf(Clip(source("a")))),
            Track(clips = listOf(Clip(still)), content = TrackContent.Audio),
          ),
        audio = AudioSpec.Remove,
      )

    val verdict = lower(composition).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeInstanceOf<FilmstripError.SourceNotExportable>()
    reason.message shouldBe stillUnsupportedMessage("browser")
  }

  @Test
  fun oddSizeIsEvenedAndReported() {
    val clip = Clip(source("a"))
    val verdict = lower(compositionOf(listOf(clip)), infos = mapOf(clip.source to info(1921, 1081))).verdict
    verdict.shouldBeInstanceOf<Verdict.Degraded>()
    verdict.plan.output.size shouldBe Size(1920, 1080)
    verdict.adjustments.any { it.kind == AdjustmentKind.ResolutionClamped } shouldBe true
  }

  // Every export here is a real decode-draw-encode pass, so a portrait clip is encoded at its own
  // portrait size rather than turned into a landscape encode the container has to correct.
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

  // A turn off the quarter turns is outside what a rotation takes, and the browser refuses it rather than guess.
  @Test
  fun unsupportedEffectRefusesWithFallback() {
    val composition = compositionOf(listOf(Clip(source("a"))), effects = listOf(Rotate(45)))
    val verdict = lower(composition).verdict
    verdict.shouldBeInstanceOf<Verdict.Incapable>()
    verdict.reasons.any { it is FilmstripError.UnsupportedEffect } shouldBe true
    val fallback = verdict.withoutUnsupported.shouldNotBeNull()
    fallback.plan.effectOrder shouldBe emptyList()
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
    // A crop to the aspect the source already has keeps every pixel and is left out of the plan, so this one cuts.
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

  // The planner folds a run of color effects per stage and the pass clamps between the two, the
  // way ffmpeg writes the clip's stage into a frame before the composition's filters run. The two
  // matrices therefore reach the shader as two rather than as their product.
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

  // The uniform holds single precision and the fold on this side runs in whatever the host has, so
  // the two agree to a tolerance rather than bit for bit.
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

  // The pass carries the matrix as authored either way. The compositor is what knows which domain
  // the frame is in, and it wraps the same entries in the shared HDR arm when it keeps a grade.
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

  // A pass this backend did not write owns the name of that uniform as much as this one does, and
  // spelling it as something other than a mat4 is a lowering the fold leaves alone rather than an
  // exception out of plan().
  @Test
  fun foreignColorUniformThatIsNotAMat4IsLeftOutOfTheFold() {
    val foreign = BrowserPlanner(listOf(ForeignPassResolver(), BuiltInEffectResolver()))
    val composition = compositionOf(listOf(Clip(source("a"), effects = listOf(Brightness(0.5f)))))

    val render =
      foreign
        .lower(
          composition,
          Ask(videoSpec(), device(VideoCodec.H264), infosOf(composition)),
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

  // Composition geometry resolves against the frame clip geometry leaves behind, not the frame it
  // produces. A composition-level Crop measuring its own output against itself would see no aspect
  // mismatch to crop away.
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
  fun secondVideoTrackIsRefused() {
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(source("a")))), Track(listOf(Clip(source("b"))))),
        audio = AudioSpec.Remove,
      )
    lower(composition).verdict.shouldBeInstanceOf<Verdict.Incapable>()
  }

  // Opus codes at 48 kHz only, so a 44.1 kHz source is resampled up to it. Opus is asked for so the AAC source is
  // encoded rather than copied.
  @Test
  fun opusPlansFortyEightKilohertzFromAFortyFourOneSource() {
    val spec = ExportSpec(audioCodec = AudioCodec.Opus)
    val lowering = audioExport(spec, listOf(BROWSER_OPUS_ENCODER), sampleRate = 44_100)

    val output =
      lowering.verdict
        .shouldBeInstanceOf<Verdict.Capable>()
        .plan.output
    output.audioCodec shouldBe AudioCodec.Opus
    output.audioFormat.shouldNotBeNull().sampleRate shouldBe 48_000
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

    // Stands in for a third-party pass that spells a uniform of the same name its own way. The fold has
    // to read past it rather than take it for a mat4.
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
