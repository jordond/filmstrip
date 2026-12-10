package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import androidx.media3.common.Effect
import androidx.media3.effect.AlphaScale
import androidx.media3.transformer.Composition
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effects.media3BlendLightGlsl
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.fill.FillFlatten
import dev.jordond.filmstrip.media3.internal.route.HlgSignalPass
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.exportRouteOf
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillPass
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.geometry.ClipPlacement
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ThroughFillLoweringTest {
  private val magenta = ArgbColor(0xFFFF00FF.toInt())
  private val under = AlphaScale(0.5f)
  private val over = AlphaScale(0.25f)

  @BeforeTest
  fun stubUri() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
  }

  @AfterTest
  fun releaseUri() {
    unmockkAll()
  }

  @Test
  fun `the route ends every item chain on the effects under the fill and the fill`() {
    val lowered = laidPlan(barredVideo = true).lowered(Media3Route.TwoInput)

    val items = lowered.sequences.single().editedMediaItems
    items shouldHaveSize 3
    items.first().isGap shouldBe true
    items.forEach { item -> item.effects.videoEffects.takeLast(2) shouldBe listOf(under, FillFlatten(ArgbColor.Black)) }
  }

  @Test
  fun `the route keeps the colour edge pass and the effects over the fill in the composition chain`() {
    val chain = laidPlan(barredVideo = true).lowered(Media3Route.TwoInput).effects.videoEffects

    chain shouldHaveSize 2
    chain[0].shouldBeInstanceOf<ThroughFillPass>()
    chain[1] shouldBe over
  }

  @Test
  fun `the route ends an item chain on the effects under the fill alone when no fill is shown`() {
    val lowered =
      composition(
        clips = listOf(clip(transitionIn = edge())),
        compositionEffects = underAndOver(),
        content = TrackContent.Video,
      ).lowered(Media3Route.TwoInput)

    lowered.sequences
      .single()
      .editedMediaItems
      .single()
      .effects.videoEffects
      .last() shouldBe under
    lowered.effects.videoEffects
      .first()
      .shouldBeInstanceOf<ThroughFillPass>()
    lowered.effects.videoEffects.drop(1) shouldBe listOf(over)
  }

  @Test
  fun `the single input route lowers the fill and every composition effect in the composition chain`() {
    val plan = laidPlan(barredVideo = true)
    val lowered = plan.lowered(Media3Route.Single)

    lowered.effects.videoEffects shouldBe plan.compositionVideoEffects()
    lowered.effects.videoEffects.map { it::class } shouldBe
      listOf(AlphaScale::class, FillFlatten::class, ThroughFillPass::class, AlphaScale::class)
    lowered.sequences.single().editedMediaItems.forEach { item ->
      item.effects.videoEffects.none { it == under || it is FillFlatten } shouldBe true
    }
  }

  @Test
  fun `the route lays each item as the single input route does ahead of its tail`() {
    val plan = laidPlan(barredVideo = false)
    val single =
      plan
        .lowered(Media3Route.Single)
        .sequences
        .single()
        .editedMediaItems
    val route =
      plan
        .lowered(Media3Route.TwoInput)
        .sequences
        .single()
        .editedMediaItems

    route.map { it.effects.videoEffects.dropLast(2) } shouldBe single.map { it.effects.videoEffects }
  }

  @Test
  fun `the route ends a kept HLG composition chain on the signal pass`() {
    val chain =
      laidPlan(
        barredVideo = true,
        hdrTransfer = HdrTransfer.Hlg,
      ).lowered(Media3Route.TwoInput).effects.videoEffects

    chain.map { it::class } shouldBe listOf(ThroughFillPass::class, AlphaScale::class, HlgSignalPass::class)
  }

  @Test
  fun `the single input route lowers a kept HLG composition chain without the signal pass`() {
    val plan = laidPlan(barredVideo = true, hdrTransfer = HdrTransfer.Hlg)
    val chain = plan.lowered(Media3Route.Single).effects.videoEffects

    chain shouldBe plan.compositionVideoEffects()
    chain.map { it::class } shouldBe
      listOf(AlphaScale::class, FillFlatten::class, ThroughFillPass::class, AlphaScale::class)
  }

  @Test
  fun `the route lowers no signal pass for a kept PQ or SDR plan`() {
    listOf(HdrTransfer.Pq, null).forEach { transfer ->
      laidPlan(barredVideo = true, hdrTransfer = transfer)
        .lowered(Media3Route.TwoInput)
        .effects.videoEffects
        .map { it::class } shouldBe listOf(ThroughFillPass::class, AlphaScale::class)
    }
  }

  @Test
  fun `an export lowers on the route its picker gives`() {
    val plan = laidPlan(barredVideo = true)
    val twoInput = Media3RoutePicker.TwoInputOnly.exportRouteOf(plan)
    val single = Media3RoutePicker.SingleInput.exportRouteOf(plan)

    val routed = plan.toMedia3(Media3ClipReads.None, twoInput, MEDIA3_TWO_LANE_MIN_SDK).effects.videoEffects
    routed[0].shouldBeInstanceOf<SlotTimes>()
    routed[1].shouldBeInstanceOf<ThroughFillPass>()

    plan
      .toMedia3(Media3ClipReads.None, single)
      .effects.videoEffects
      .first() shouldBe under
  }

  @Test
  fun `the pass sits after the fill when it is shown and before the overlay`() {
    val under = AlphaScale(0.5f)
    val over = AlphaScale(0.25f)
    val effects =
      composition(
        clips = listOf(barred(transitionOut = edge())),
        compositionEffects = listOf(resolvedEffect(under), resolvedEffect(over, EffectStage.Composite)),
      ).compositionVideoEffects()

    effects.size shouldBe 4
    effects[0] shouldBe under
    effects[1].shouldBeInstanceOf<FillFlatten>()
    effects[2].shouldBeInstanceOf<ThroughFillPass>()
    effects[3] shouldBe over
  }

  @Test
  fun `the pass follows the composition effects when no fill is shown`() {
    val under = AlphaScale(0.5f)
    val over = AlphaScale(0.25f)
    val effects =
      composition(
        clips = listOf(clip(transitionIn = edge())),
        compositionEffects = listOf(resolvedEffect(under), resolvedEffect(over, EffectStage.Composite)),
      ).compositionVideoEffects()

    effects.size shouldBe 3
    effects[0] shouldBe under
    effects[1].shouldBeInstanceOf<ThroughFillPass>()
    effects[2] shouldBe over
  }

  @Test
  fun `a clip partner is left to the lanes on the frame processor route and fails the one video input route`() {
    val plan = composition(clips = listOf(clip(transitionIn = edge(partner = TransitionPartner.Clip(0)))))
    plan.compositionVideoEffects(route = Media3Route.TwoInput).shouldBeEmpty()
    val single = { plan.compositionVideoEffects(route = Media3Route.Single) }
    assertFailsWith<IllegalStateException>(block = single).message shouldContain "one video input"
  }

  @Test
  fun `a plan with no transition lowers no pass`() {
    composition(clips = listOf(clip())).compositionVideoEffects().shouldBeEmpty()
    composition(clips = listOf(barred())).compositionVideoEffects().size shouldBe 1
    composition(clips = listOf(barred())).compositionVideoEffects().single().shouldBeInstanceOf<FillFlatten>()
  }

  @Test
  fun `two lowerings of one plan are equal and a changed duration is not`() {
    fun passOf(edge: ResolvedTransition): Effect =
      composition(clips = listOf(clip(transitionIn = edge))).compositionVideoEffects().single()

    passOf(edge()) shouldBe passOf(edge())
    passOf(edge()).hashCode() shouldBe passOf(edge()).hashCode()
    passOf(edge()) shouldNotBe passOf(edge(slots = 0L..11L))
    passOf(edge()) shouldNotBe passOf(edge(color = ArgbColor(0xFF308020.toInt())))
  }

  @Test
  fun `a pass reads both edges of a clip`() {
    val pass =
      composition(clips = listOf(clip(transitionIn = edge(0L..4L), transitionOut = edge(25L..29L))))
        .compositionVideoEffects()
        .single()
        .shouldBeInstanceOf<ThroughFillPass>()

    pass.edges.map { it.slots } shouldBe listOf(0L..4L, 25L..29L)
    pass.edges.map { it.colourIsLater } shouldBe listOf(false, true)
  }

  @Test
  fun `an audio track draws no pass`() {
    composition(clips = listOf(clip(transitionIn = edge())), content = TrackContent.Audio)
      .compositionVideoEffects()
      .shouldBeEmpty()
  }

  @Test
  fun `a kept HDR grade is drawn and only a colour partner is drawn`() {
    val driver =
      Media3Driver(
        prober = MediaProber { error("no probe") },
        components = ComponentRegistry.Builder().build(),
        routes = Media3RoutePicker.Device,
      )

    driver.transitionLimit(ask(TransitionShape.WithColour, hdrTransfer = null)).shouldBeNull()
    driver.transitionLimit(ask(TransitionShape.WithColour, hdrTransfer = HdrTransfer.Hlg)).shouldBeNull()
    driver.transitionLimit(ask(TransitionShape.BetweenVideos, hdrTransfer = null)) shouldBe MEDIA3_ONE_VIDEO_INPUT
    driver.transitionLimit(ask(TransitionShape.WithStill, hdrTransfer = null)) shouldBe MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `a kept grade lowers the pass onto its transfer`() {
    listOf(HdrTransfer.Pq, HdrTransfer.Hlg, null).forEach { transfer ->
      passOn(transfer).transfer shouldBe transfer
    }
  }

  @Test
  fun `a kept PQ grade mixes the picture and the colour in display light`() {
    val shader = passOn(HdrTransfer.Pq).fragmentShader(useHdr = true)

    shader shouldContain media3BlendLightGlsl(HdrTransfer.Pq)
    shader shouldContain LIGHT_MIX
  }

  @Test
  fun `a kept HLG grade mixes the picture and the colour in display light`() {
    val shader = passOn(HdrTransfer.Hlg).fragmentShader(useHdr = true)

    shader shouldContain media3BlendLightGlsl(HdrTransfer.Hlg)
    shader shouldContain LIGHT_MIX
  }

  @Test
  fun `an SDR plan keeps the code mix it drew before`() {
    CODE_MIX_LINES.forEach { line ->
      passOn(null).fragmentShader(useHdr = false) shouldContain line
      passOn(null).fragmentShader(useHdr = true) shouldContain line
    }
    passOn(null).fragmentShader(useHdr = false) shouldNotContain "BlendLight"
  }

  @Test
  fun `a kept grade drawn on an SDR pipeline mixes codes`() {
    HdrTransfer.entries.forEach { transfer ->
      CODE_MIX_LINES.forEach { line -> passOn(transfer).fragmentShader(useHdr = false) shouldContain line }
    }
  }

  private fun underAndOver(): List<ResolvedEffect> =
    listOf(resolvedEffect(under), resolvedEffect(over, EffectStage.Composite))

  private fun laidPlan(
    barredVideo: Boolean,
    hdrTransfer: HdrTransfer? = null,
  ): ResolvedComposition {
    val video =
      if (barredVideo) {
        barred(span = TimeRange.of(LEAD, LEAD + 1.seconds))
      } else {
        clip(span = TimeRange.of(LEAD, LEAD + 1.seconds))
      }
    val still =
      clip(
        source = MediaSource.Image(ImageSource.ofPath("/fixtures/still.jpeg"), 1.seconds),
        span = TimeRange.of(LEAD + 1.seconds, LEAD + 2.seconds),
        transitionOut = edge(60L..71L),
      )
    return composition(
      clips = listOf(video, still),
      compositionEffects = underAndOver(),
      trackStart = LEAD,
      content = TrackContent.Video,
      hdrTransfer = hdrTransfer,
    )
  }

  private fun ResolvedComposition.lowered(route: Media3Route): Composition =
    toMedia3(UnwrappedEffects, Media3ClipReads.None, ownsAudioSpeed = true, exactLengths = true, route = route)

  private fun passOn(transfer: HdrTransfer?): ThroughFillPass =
    composition(
      clips = listOf(clip(transitionIn = edge(0L..4L), transitionOut = edge(25L..29L))),
      hdrTransfer = transfer,
    ).compositionVideoEffects()
      .single()
      .shouldBeInstanceOf<ThroughFillPass>()

  private fun ask(
    shape: TransitionShape,
    hdrTransfer: HdrTransfer?,
  ) =
    TransitionAsk(TransitionKind.Dissolve, shape, drawsPicture = true, overlapsSound = false, hdrTransfer = hdrTransfer)

  private fun edge(
    slots: LongRange = 0L..9L,
    color: ArgbColor = magenta,
    partner: TransitionPartner = TransitionPartner.Colour(color),
  ) = ResolvedTransition(
    kind = TransitionKind.Dissolve,
    window = TimeRange.of(Duration.ZERO, 400.milliseconds),
    slots = slots,
    easing = Easing.Linear,
    partner = partner,
  )

  private fun barred(
    transitionOut: ResolvedTransition? = null,
    span: TimeRange = TimeRange.of(Duration.ZERO, 1.seconds),
  ): ResolvedClip =
    clip(
      size = PORTRAIT,
      placement = placementOf(PORTRAIT, listOf(emptyList()), OUTPUT),
      transitionOut = transitionOut,
      span = span,
    )

  private fun composition(
    compositionEffects: List<ResolvedEffect> = emptyList(),
    clips: List<ResolvedClip> = listOf(clip()),
    content: TrackContent = TrackContent.AudioAndVideo,
    hdrTransfer: HdrTransfer? = null,
    trackStart: Duration = Duration.ZERO,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(content = content, looping = false, start = trackStart, clips = clips, layer = null),
        ),
      compositionEffects = compositionEffects,
      output =
        OutputFormat(
          size = OUTPUT,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = OUTPUT,
      fill = Fill.Black,
      duration = clips.maxOf { checkNotNull(it.span.endExclusive) },
      hdr = ResolvedHdr.Keep,
      hdrTransfer = hdrTransfer,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = ExportPath.Transcode,
    )

  private fun clip(
    size: Size = Size(640, 360),
    placement: ClipPlacement = ClipPlacement.Filling,
    transitionIn: ResolvedTransition? = null,
    transitionOut: ResolvedTransition? = null,
    source: MediaSource = MediaSource.ofPath("clip.mp4"),
    span: TimeRange = TimeRange.of(Duration.ZERO, 1.seconds),
  ): ResolvedClip =
    ResolvedClip(
      source = source,
      info =
        MediaInfo(
          duration = 1.seconds,
          video =
            VideoTrackInfo(
              codedSize = size,
              displaySize = size,
              rotationDegrees = 0,
              pixelAspectRatio = 1f,
              frameRate = FrameRate.of(30),
              codec = trackCodecOf("avc1"),
              bitDepth = 8,
              colorSpace = ColorSpace.Bt709,
              hdrTransfer = null,
              bitrate = null,
              hasAlpha = false,
            ),
          audioTracks = emptyList(),
          isExportable = true,
        ),
      start = Duration.ZERO,
      end = 1.seconds,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, 1.seconds),
      startsAtKeyFrame = false,
      span = span,
      sourceIndex = 0,
      lane = 0,
      placement = placement,
      transitionIn = transitionIn,
      transitionOut = transitionOut,
    )

  private fun resolvedEffect(
    effect: Effect,
    stage: EffectStage = EffectStage.Color,
  ) = ResolvedEffect(EffectId("test"), PlatformEffect(effect), stage)

  private companion object {
    val OUTPUT = Size(320, 180)
    val PORTRAIT = Size(360, 640)
    val LEAD = 400.milliseconds

    const val LIGHT_MIX = "gl_FragColor = vec4(fromBlendLight(from + (to - from) * uProgress), 1.0);"

    val CODE_MIX_LINES =
      listOf(
        "vec3 frame = texture2D(uTexSampler, vTexSamplingCoord).rgb;",
        "vec3 from = mix(uColour, frame, uColourIsLater);",
        "vec3 to = mix(frame, uColour, uColourIsLater);",
        "gl_FragColor = vec4(from + (to - from) * uProgress, 1.0);",
      )
  }
}
