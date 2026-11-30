package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.SMPTE_C_PRIMARIES
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.color.Invert
import dev.jordond.filmstrip.effects.geometry.Flip
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.SD_COLOR_FILTER
import dev.jordond.filmstrip.ffmpeg.internal.lowering.SdColor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.bt709Tags
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ffmpegEncoderNamed
import dev.jordond.filmstrip.ffmpeg.internal.lowering.filterNames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.FlipAxis
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.hdr.TONE_MAP_BT2020_TO_BT709
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

/**
 * Plans read for their colour: which clip is tone mapped, what an HDR export keeps, and what a clip on SD
 * primaries writes.
 */
class PlannerColorTest : PlannerCase() {
  // Nothing here encodes HDR, so an untouched grade written into an 8-bit file is the washed-out
  // frame the pixels decode to. The curve runs ahead of every effect, and only on the graded clip.
  @Test
  fun `tone-maps only the clip that carries a grade`() {
    val composition = Composition(listOf(Track(listOf(Clip(graded), Clip(landscape)))))

    val graph = capableGraph(composition, ExportSpec(), toolchain(TONE_MAPPING))

    val matrix = TONE_MAP_BT2020_TO_BT709.red
    Regex("geq=").findAll(graph).count() shouldBe 1
    Regex("colorchannelmixer=rr=${matrix.r}:rg=${matrix.g}:rb=${matrix.b}").findAll(graph).count() shouldBe 1
    // The tone-mapped clip's frames, and every frame the graph hands the encoder.
    Regex("setparams=color_primaries=bt709:color_trc=bt709:colorspace=bt709:range=tv").findAll(graph).count() shouldBe 2
    graph shouldNotContain "zscale"
    graph shouldNotContain "tonemap"
  }

  // A copy would already preserve this clip's grade untouched, so the rotation is what forces the
  // tone map this test is actually about.
  @Test
  fun `reports the tone map it performs`() {
    val composition = Composition(listOf(Track(listOf(Clip(graded, effects = listOf(Rotate(90)))))))

    val verdict = planner(toolchain(TONE_MAPPING)).lower(composition, Ask(ExportSpec(), device(), infos)).verdict

    verdict.shouldBeInstanceOf<Verdict.Degraded>().adjustments.map { it.kind } shouldBe
      listOf(AdjustmentKind.HdrToneMapped)
  }

  // Without lut1d, geq and colorchannelmixer there is no curve to run, and claiming the tone map
  // anyway would write the grade straight into an SDR file and call it done. The rotation rules out the copy that
  // would otherwise have preserved the grade with no tone map needed at all.
  @Test
  fun `refuses a graded source on a build that cannot run the tone curve`() {
    val composition = Composition(listOf(Track(listOf(Clip(graded, effects = listOf(Rotate(90)))))))

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(), infos)).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeInstanceOf<FilmstripError.InvalidComposition>().message shouldContain
      "neither encode it nor tone-map it"
  }

  // The device measured an HDR-capable encoder, so the grade rides straight through to it instead
  // of being tone-mapped, and the codec ladder pins to the one profile that can carry it. A copy
  // would preserve HDR without ever touching this code, so the source carries a codec this backend
  // cannot copy and the plan is forced to actually encode.
  @Test
  fun `keeps hdr and writes the encoder's own pixel format when the device can encode it`() {
    val source = MediaSource.of("/clips/graded-mpeg2.mov")
    val composition = Composition(listOf(Track(listOf(Clip(source)))))
    val device = device(listOf(VideoCodec.H264, VideoCodec.Hevc), supportsHdrEncoding = true)
    val sourceInfos =
      infos + (source to info(Size(1920, 1080), 4_000.milliseconds, hdr = HdrTransfer.Pq, codec = "mpeg2video"))

    val lowering = planner().lower(composition, Ask(ExportSpec(hdr = HdrMode.KeepHdr), device, sourceInfos))

    val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.output.videoCodec shouldBe VideoCodec.Hevc

    val invocation = lowering.graph!!
    invocation.hdrTransfer shouldBe HdrTransfer.Pq
    val encoder = checkNotNull(ffmpegEncoderNamed(invocation.videoEncoder!!))
    invocation.filterGraph shouldContain "format=pix_fmts=${encoder.hdrPixelFormat}"
  }

  // An HLG source is not PQ, and writing it as PQ would tag the file with a curve the pixels were
  // never graded to.
  @Test
  fun `carries HLG rather than assuming PQ`() {
    val hlg = MediaSource.of("/clips/hlg.mov")
    val composition = Composition(listOf(Track(listOf(Clip(hlg)))))
    val device = device(listOf(VideoCodec.H264, VideoCodec.Hevc), supportsHdrEncoding = true)
    val hlgInfos = infos + (hlg to info(Size(1920, 1080), 4_000.milliseconds, hdr = HdrTransfer.Hlg))

    val lowering = planner().lower(composition, Ask(ExportSpec(hdr = HdrMode.KeepHdr), device, hlgInfos))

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
          .lower(composition, Ask(ExportSpec(), device(), infos), sdColors = mapOf(landscape to color))
          .verdict

      val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
      reason.shouldBeInstanceOf<FilmstripError.InvalidComposition>().message shouldContain "no $filter filter"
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
            Ask(ExportSpec(), device(), infos),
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
          .lower(composition, Ask(ExportSpec(), device(), infos), sdColors = sd)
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
            Ask(ExportSpec(), device(), infos),
            sdColors = sd,
          ).graph,
      )

    val moved = lowered(Fill.Solid(0xFFC84632.toInt()))
    moved.filterGraph shouldContain bt709Tags().render()
    moved.previewColor shouldBe emptyList()
    moved.filterGraph shouldContain "colorspace=ispace=smpte170m:iprimaries=smpte170m"

    listOf(
      lowered(Fill.Solid(0xFF808080.toInt())),
      lowered(Fill.Black),
      lowered(Fill.Solid(0xFFC84632.toInt()), OutputFrame.Auto),
    ).forEach { kept ->
      kept.filterGraph shouldNotContain bt709Tags().render()
      kept.filterGraph shouldNotContain SD_COLOR_FILTER
      kept.previewColor.single().name shouldBe SD_COLOR_FILTER
    }
  }
}
