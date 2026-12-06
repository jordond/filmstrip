package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.Effect
import androidx.media3.effect.AlphaScale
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
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.fill.FillFlatten
import dev.jordond.filmstrip.media3.internal.transition.MEDIA3_ONE_VIDEO_INPUT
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
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ThroughFillLoweringTest {
  private val magenta = ArgbColor(0xFFFF00FF.toInt())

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
      Media3Driver(prober = MediaProber { error("no probe") }, components = ComponentRegistry.Builder().build())

    driver.transitionLimit(ask(TransitionShape.WithColour, hdr = false)).shouldBeNull()
    driver.transitionLimit(ask(TransitionShape.WithColour, hdr = true)).shouldBeNull()
    driver.transitionLimit(ask(TransitionShape.BetweenVideos, hdr = false)) shouldBe MEDIA3_ONE_VIDEO_INPUT
    driver.transitionLimit(ask(TransitionShape.WithStill, hdr = false)) shouldBe MEDIA3_ONE_VIDEO_INPUT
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
    passOn(null).fragmentShader(useHdr = false) shouldBe CODE_MIX_SHADER
    passOn(null).fragmentShader(useHdr = true) shouldBe CODE_MIX_SHADER
    passOn(null).fragmentShader(useHdr = false) shouldNotContain "BlendLight"
  }

  @Test
  fun `a kept grade drawn on an SDR pipeline mixes codes`() {
    HdrTransfer.entries.forEach { transfer ->
      passOn(transfer).fragmentShader(useHdr = false) shouldBe CODE_MIX_SHADER
    }
  }

  private fun passOn(transfer: HdrTransfer?): ThroughFillPass =
    composition(
      clips = listOf(clip(transitionIn = edge(0L..4L), transitionOut = edge(25L..29L))),
      hdrTransfer = transfer,
    ).compositionVideoEffects()
      .single()
      .shouldBeInstanceOf<ThroughFillPass>()

  private fun ask(
    shape: TransitionShape,
    hdr: Boolean,
  ) = TransitionAsk(TransitionKind.Dissolve, shape, drawsPicture = true, overlapsSound = false, hdr = hdr)

  private fun edge(
    slots: LongRange = 0L..9L,
    color: ArgbColor = magenta,
  ) = ResolvedTransition(
    kind = TransitionKind.Dissolve,
    window = TimeRange.of(Duration.ZERO, 400.milliseconds),
    slots = slots,
    easing = Easing.Linear,
    partner = TransitionPartner.Colour(color),
  )

  private fun barred(transitionOut: ResolvedTransition? = null): ResolvedClip =
    clip(
      size = PORTRAIT,
      placement = placementOf(PORTRAIT, listOf(emptyList()), OUTPUT),
      transitionOut = transitionOut,
    )

  private fun composition(
    compositionEffects: List<ResolvedEffect> = emptyList(),
    clips: List<ResolvedClip> = listOf(clip()),
    content: TrackContent = TrackContent.AudioAndVideo,
    hdrTransfer: HdrTransfer? = null,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks = listOf(ResolvedTrack(content = content, looping = false, start = Duration.ZERO, clips = clips)),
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
      duration = 1.seconds,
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
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.ofPath("clip.mp4"),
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
      span = TimeRange.of(Duration.ZERO, 1.seconds),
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

    const val LIGHT_MIX = "gl_FragColor = vec4(fromBlendLight(from + (to - from) * uProgress), 1.0);"

    val CODE_MIX_SHADER =
      """
      #version 100
      precision highp float;
      uniform sampler2D uTexSampler;
      uniform vec3 uColour;
      uniform float uProgress;
      uniform float uColourIsLater;
      varying vec2 vTexSamplingCoord;
      void main() {
        vec3 frame = texture2D(uTexSampler, vTexSamplingCoord).rgb;
        vec3 from = mix(uColour, frame, uColourIsLater);
        vec3 to = mix(frame, uColour, uColourIsLater);
        gl_FragColor = vec4(from + (to - from) * uProgress, 1.0);
      }
      """.trimIndent()
  }
}
