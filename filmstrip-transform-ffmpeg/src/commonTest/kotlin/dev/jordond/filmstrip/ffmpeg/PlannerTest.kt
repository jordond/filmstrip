package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.EnvelopePoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.color.HueRotate
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.CropRect
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.ffmpeg.internal.lowering.EXPRESSION_SEGMENTS
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ReadStill
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.process.READS_FILES
import dev.jordond.filmstrip.ffmpeg.internal.process.readablePath
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.transform.internal.encode.resolveVideoBitrate
import dev.jordond.filmstrip.transform.internal.geometry.MeasuredFrame
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.negotiation.LAYER_LOOPING_PENDING
import dev.jordond.filmstrip.transform.internal.negotiation.LAYER_TRANSITIONS_PENDING
import dev.jordond.filmstrip.transform.internal.negotiation.fittedBetween
import dev.jordond.filmstrip.transform.internal.resolve.curveOver
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class PlannerTest : PlannerCase() {
  @Test
  fun `reframes to the requested aspect and height`() {
    val composition =
      Composition(listOf(Track(listOf(Clip(landscape, effects = listOf(Crop(AspectRatio.Portrait)))))))

    val plan = capablePlan(composition, ExportSpec(heightPx = 720))

    plan.output.size shouldBe Size(404, 720)
    plan.output.frameRate shouldBe FrameRate.of(30)
    plan.effectOrder.map { it.spec.id } shouldBe listOf(EffectIds.CROP)
  }

  @Test
  fun `is handed no effect that renders nothing`() {
    val inert = listOf(Brightness(1f), HueRotate(360f), Crop(AspectRatio(16, 9)), Rotate(360))
    val composition = Composition(listOf(Track(listOf(Clip(landscape, effects = inert)))))
    val plain = Composition(listOf(Track(listOf(Clip(landscape)))))

    capableGraph(composition, ExportSpec(heightPx = 360)) shouldBe capableGraph(plain, ExportSpec(heightPx = 360))
    capablePlan(composition, ExportSpec(heightPx = 360)).inertNotices.size shouldBe inert.size
  }

  @Test
  fun `is handed no brightness its track undoes`() {
    val composition =
      Composition(
        listOf(Track(listOf(Clip(landscape, effects = listOf(Brightness(2f)))), effects = listOf(Brightness(0.5f)))),
      )
    val plain = Composition(listOf(Track(listOf(Clip(landscape)))))

    capableGraph(composition, ExportSpec(heightPx = 360)) shouldBe capableGraph(plain, ExportSpec(heightPx = 360))
    capablePlan(composition, ExportSpec(heightPx = 360)).inertNotices.size shouldBe 2
  }

  @Test
  fun `normalises every clip before the concat`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape), Clip(portrait)))))

    val graph = capableGraph(composition, ExportSpec(heightPx = 360))

    graph shouldContain "[0:v]"
    graph shouldContain "[1:v]"
    graph shouldContain "concat=n=2:v=1:a=0"
    graph shouldContain "setsar=r=1"
    Regex("scale=").findAll(graph).count() shouldBe 2
  }

  @Test
  fun `crops each clip in its own frame when the crop is on the composition`() {
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(landscape), Clip(portrait)))),
        effects = listOf(CropRect(NormalizedRect(left = 0f, top = 0f, right = 0.5f, bottom = 1f))),
      )

    val graph = capableGraph(composition, ExportSpec())

    graph shouldContain "crop=w=960:h=1080:x=0:y=0"
    graph shouldContain "crop=w=540:h=1920:x=0:y=0"
  }

  @Test
  fun `overlays a watermark declared on a clip`() {
    val mark = ImageOverlay(ImageSource.ofBytes(OrientedPictures.png()), Corner.TopStart)
    val composition =
      Composition(listOf(Track(listOf(Clip(landscape, effects = listOf(mark)), Clip(portrait)))))

    val invocation = planner().lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).graph!!

    invocation.filterGraph shouldContain "[v0m0pre][v0m0a0]overlay=x=42:y=42:eof_action=pass:format=yuv420"
    val height = mark.placedOn(Size(1920, 1080), OrientedPictures.SIZE).size.height
    invocation.filterGraph shouldContain "[2:v]scale=w=384:h=$height,format=pix_fmts=rgba"
    invocation.inputs.size shouldBe 3
  }

  @Test
  fun `loops the overlay image across the clip it is drawn on`() {
    val mark = ImageOverlay(ImageSource.ofBytes(OrientedPictures.png()), Corner.TopStart)
    val composition =
      Composition(listOf(Track(listOf(Clip(landscape, effects = listOf(mark)), Clip(portrait)))))

    val invocation = planner().lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).graph!!

    val image = invocation.inputs[2]
    image.loopFrameRate shouldBe FrameRate.of(30)
    image.durationSeconds shouldBe 4.0 + 1.0 / 30f
  }

  @Test
  fun `writes a clip's window against the clip's own clock`() {
    val mark =
      ImageOverlay(
        image = ImageSource.ofBytes(OrientedPictures.png()),
        corner = Corner.TopStart,
        visibleDuring = TimeRange.of(5_000.milliseconds, 6_000.milliseconds),
      )
    val composition =
      Composition(listOf(Track(listOf(Clip(landscape), Clip(portrait, effects = listOf(mark))))))

    val build = toolchain(CATALOGUE_FILTERS + "colorchannelmixer")
    val graph =
      planner(
        build,
      ).lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).graph!!.filterGraph

    val gate =
      Regex("""colorchannelmixer=aa=0:enable=not\(gte\(t\\,([^)]+)\)\*lt\(t\\,([^)]+)\)\),setpts=expr=PTS-STARTPTS""")
    val (open, shut) = withClue(graph) { gate.find(graph).shouldNotBeNull() }.destructured
    ceil(open.toDouble() * 30).toLong() shouldBe outputSlotOf(1.seconds, FrameRate.of(30))
    ceil(shut.toDouble() * 30).toLong() shouldBe outputSlotOf(2.seconds, FrameRate.of(30))
  }

  @Test
  fun `loops a composition overlay across the whole composition`() {
    val mark = ImageOverlay(ImageSource.ofBytes(OrientedPictures.png()), Corner.TopStart)
    val composition =
      Composition(listOf(Track(listOf(Clip(landscape), Clip(portrait)))), effects = listOf(mark))

    val invocation = planner().lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).graph!!

    invocation.inputs.last().durationSeconds shouldBe 7.0 + 1.0 / 30f
  }

  @Test
  fun `trims to the requested window`() {
    val composition =
      Composition(
        listOf(Track(listOf(Clip(landscape, trim = TimeRange.of(1_000.milliseconds, 3_000.milliseconds))))),
      )

    capableGraph(composition, ExportSpec()) shouldContain "trim=start=1.000000:end=3.000000"
  }

  @Test
  fun `mixes a music bed without normalising`() {
    val composition =
      Composition(
        listOf(
          Track(listOf(Clip(landscape))),
          Track(
            clips = listOf(Clip(music)),
            content = TrackContent.Audio,
            audio = AudioLevel.Volume(0.3f),
            start = 1_000.milliseconds,
          ),
        ),
      )

    val graph = capableGraph(composition, ExportSpec())

    graph shouldContain "amix=inputs=2:duration=longest:dropout_transition=0:normalize=0"
    graph shouldContain "adelay=delays=1000:all=1"
    graph shouldContain "volume=volume=0.3"
    graph shouldNotContain "asetnsamples"
    graph shouldNotContain "eval=frame"
  }

  @Test
  fun `a clip fade lowers to a volume expression over the curve it resolved`() {
    val fade = 1_000.milliseconds
    val level = AudioLevel.Envelope(listOf(EnvelopePoint(Duration.ZERO, 0f), EnvelopePoint(fade, 1f)))
    val composition = Composition(listOf(Track(listOf(Clip(landscape, audio = level)))))

    val graph = capableGraph(composition, ExportSpec())
    val clipLength = infos.getValue(landscape).duration
    val curve = level.curveOver(clipLength)
    val ramp = curve.segments.first()

    graph shouldContain "eval=frame"
    graph shouldContain "if(lt(t\\,${formatSeconds(ramp.end.toDouble(DurationUnit.SECONDS))})"
    graph shouldContain "${ramp.startGain}+(${ramp.endGain}-${ramp.startGain})*clip("
    graph shouldContain "\\,${curve.gainAt(clipLength)})"
  }

  @Test
  fun `a curve too long for one volume node is chained across several`() {
    val level =
      AudioLevel.Envelope(
        (0..MANY_POINTS).map { EnvelopePoint((it * 50).milliseconds, it.toFloat() / MANY_POINTS) },
      )
    val composition = Composition(listOf(Track(listOf(Clip(landscape, audio = level)))))

    val graph = capableGraph(composition, ExportSpec())
    val segments = level.curveOver(infos.getValue(landscape).duration).segments.size

    Regex("volume=volume=").findAll(graph).count() shouldBe
      (segments + EXPRESSION_SEGMENTS - 1) / EXPRESSION_SEGMENTS
    Regex(":eval=frame").findAll(graph).count() shouldBe
      (segments + EXPRESSION_SEGMENTS - 1) / EXPRESSION_SEGMENTS
    Regex("asetnsamples").findAll(graph).count() shouldBe 1
  }

  @Test
  fun `a ramping gain cuts the frames volume steps on`() {
    val level = AudioLevel.Envelope(listOf(EnvelopePoint(Duration.ZERO, 0f), EnvelopePoint(1_000.milliseconds, 1f)))
    val composition = Composition(listOf(Track(listOf(Clip(landscape, audio = level)))))

    capableGraph(composition, ExportSpec()) shouldContain "asetnsamples=n=64:p=0"
  }

  @Test
  fun `plans text beside the clip's other effects`() {
    val composition =
      Composition(listOf(Track(listOf(Clip(landscape, effects = listOf(Rotate(90), TextOverlay("hi")))))))

    val lowered = planner().lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap()))
    val verdict = lowered.verdict.shouldBeInstanceOf<Verdict.Capable>()

    verdict.plan.effectOrder.map { it.spec.id } shouldBe listOf(EffectIds.ROTATE, EffectIds.TEXT_OVERLAY)
    lowered.graph.shouldNotBeNull().filterGraph shouldContain "overlay="
  }

  @Test
  fun `plans a second video track as a layer`() {
    val composition =
      Composition(listOf(Track(listOf(Clip(landscape))), Track(listOf(Clip(portrait)))))

    val lowered =
      planner(toolchain(CATALOGUE_FILTERS + "blend"))
        .lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap()))
    lowered.verdict.shouldBeInstanceOf<Verdict.Capable>()
    lowered.graph.shouldNotBeNull().filterGraph shouldContain "[l1mix]"
  }

  @Test
  fun `plans a still on the primary and on an audio track`() {
    val still = MediaSource.Image(ImageSource.ofPath("/photos/one.png"), 3_000.milliseconds)
    val stillInfo = imageMediaInfoOf(Size(1920, 1080), EXIF_ORIENTATION_NORMAL, "png", 3_000.milliseconds)
    val onPrimary = Composition(listOf(Track(listOf(Clip(still)))))
    val onAudio =
      Composition(
        listOf(
          Track(listOf(Clip(landscape))),
          Track(clips = listOf(Clip(still)), content = TrackContent.Audio),
        ),
      )

    for (composition in listOf(onPrimary, onAudio)) {
      val ask = Ask(ExportSpec(), device(), infos + (still to stillInfo), undecodable = emptyMap())
      val stills =
        planner(toolchain(CATALOGUE_FILTERS + setOf("loop", "sidedata"))).stillAsksOf(composition, ask).associateWith {
          ReadStill(ImageSource.ofPath("/photos/one.png"), Size(1920, 1080), PictureOrientation.Normal)
        }

      val lowered =
        planner(
          toolchain(CATALOGUE_FILTERS + setOf("loop", "sidedata")),
        ).lower(composition, ask, stills = stills)

      lowered.verdict.shouldBeInstanceOf<Verdict.Capable>()
      lowered.graph.shouldNotBeNull()
    }
  }

  @Test
  fun `refuses a looping layer of stills and a transition on one`() {
    val still = MediaSource.Image(ImageSource.ofPath("/photos/one.png"), 1_000.milliseconds)
    val stillInfo = imageMediaInfoOf(Size(1920, 1080), EXIF_ORIENTATION_NORMAL, "png", 1_000.milliseconds)
    val dissolved = Clip(still).withTransitionIn(Transition(TransitionKind.Dissolve, 200.milliseconds))
    val looping = Composition(listOf(Track(listOf(Clip(landscape))), Track(listOf(Clip(still)), looping = true)))
    val transitioned = Composition(listOf(Track(listOf(Clip(landscape))), Track(listOf(Clip(still), dissolved))))

    listOf(looping to LAYER_LOOPING_PENDING, transitioned to LAYER_TRANSITIONS_PENDING).forEach { (composition, why) ->
      val ask = Ask(ExportSpec(), device(), infos + (still to stillInfo), undecodable = emptyMap())

      planner(toolchain(CATALOGUE_FILTERS + setOf("loop", "sidedata")))
        .lower(composition, ask)
        .verdict
        .shouldBeInstanceOf<Verdict.Incapable>()
        .reasons
        .single()
        .message shouldBe why
    }
  }

  @Test
  fun `reads a file uri as the path it names`() {
    readablePath(MediaSource.ofUri("file:///clips/my%20holiday.mp4")) shouldBe "/clips/my holiday.mp4"
  }

  @Test
  fun `leaves a path alone`() {
    readablePath(MediaSource.ofPath("/clips/my holiday.mp4")) shouldBe "/clips/my holiday.mp4"
    readablePath(MediaSource.ofUri("/clips/my holiday.mp4")) shouldBe "/clips/my holiday.mp4"
  }

  @Test
  fun `refuses a uri this backend cannot open`() {
    readablePath(MediaSource.ofUri("http://example.com/clips/one.mp4")) shouldBe null
    readablePath(MediaSource.ofUri("content://media/external/video/1")) shouldBe null
  }

  @Test
  fun `refuses a file uri naming another host`() {
    readablePath(MediaSource.ofUri("file://host/clips/one.mp4")) shouldBe null
  }

  @Test
  fun `opens a clip named by a file uri at the decoded path`() {
    val source = MediaSource.ofUri("file:///clips/my%20holiday.mp4")
    val composition = Composition(listOf(Track(listOf(Clip(source)))))
    val infos = mapOf(source to info(Size(1920, 1080), 4_000.milliseconds))

    val invocation = planner().lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).graph!!

    invocation.inputs
      .first()
      .source
      .shouldBeInstanceOf<InputSource.OfPath>()
      .path shouldBe "/clips/my holiday.mp4"
  }

  @Test
  fun `refuses a clip named by a uri this backend cannot open`() {
    val source = MediaSource.ofUri("content://media/external/video/1")
    val composition = Composition(listOf(Track(listOf(Clip(source)))))

    val verdict =
      planner()
        .lower(
          composition,
          Ask(ExportSpec(), device(), emptyMap(), undecodable = emptyMap()),
        ).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeInstanceOf<FilmstripError.SourceUnreadable>().message shouldBe READS_FILES
  }

  @Test
  fun `rounds an odd frame down and reports it`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))

    val verdict =
      planner()
        .lower(
          composition,
          Ask(ExportSpec(heightPx = 721), device(), infos, undecodable = emptyMap()),
        ).verdict
    verdict.shouldBeInstanceOf<Verdict.Degraded>()
    val alignment = device().video.single().sizeAlignment
    verdict.plan.output.size shouldBe
      MeasuredFrame(Size(1282, 721), Size(1920, 1080).aspect).fittedBetween(null, null, alignment)
    verdict.adjustments.map { it.kind } shouldBe listOf(AdjustmentKind.ResolutionClamped)
  }

  @Test
  fun `encodes at the bitrate the planner settled on`() {
    val composition = Composition(listOf(Track(listOf(Clip(landscape)))))
    val lowered =
      planner().lower(
        composition,
        Ask(ExportSpec(heightPx = 720), device(), infos, undecodable = emptyMap()),
      )
    val plan = lowered.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    val arguments =
      lowered.graph
        .shouldNotBeNull()
        .arguments(toolchain(), FfmpegConfig(), listOf("/clips/landscape.mp4"), emptyList(), "/out.mp4")

    plan.output.bitrate shouldBe
      resolveVideoBitrate(VideoQuality.High, VideoCodec.H264, Size(1280, 720), FrameRate.of(30))
    arguments[arguments.indexOf("-b:v") + 1] shouldBe
      plan.output.bitrate
        ?.bitsPerSecond
        .toString()
  }

  private companion object {
    const val MANY_POINTS = 60
  }
}
