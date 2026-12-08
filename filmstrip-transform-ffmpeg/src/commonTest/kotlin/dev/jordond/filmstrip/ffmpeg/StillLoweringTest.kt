package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.overlay.orientationNodes
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegPlanner
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ReadStill
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.limitAdjustments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.loopedAsks
import dev.jordond.filmstrip.ffmpeg.internal.lowering.pictureSlots
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewArguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.transform.internal.LoweredExport
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class StillLoweringTest {
  private val photo = MediaSource.Image(ImageSource.ofBytes(OrientedPictures.png()), 2.seconds)
  private val video = MediaSource.ofPath("/clips/video.mp4")
  private val bed = MediaSource.ofPath("/clips/bed.m4a")
  private val planner = FfmpegPlanner(TOOLCHAIN, listOf(BuiltInEffectResolver()))

  private fun infos(tag: Int = 1): Map<MediaSource, MediaInfo> =
    mapOf(
      photo to imageMediaInfoOf(FRAME, tag, "png", 2.seconds),
      video to
        MediaInfo(
          duration = 10.seconds,
          video =
            VideoTrackInfo(
              FRAME,
              FRAME,
              0,
              1f,
              FrameRate.of(RATE),
              trackCodecOf("avc1"),
              8,
              ColorSpace.Bt709,
              null,
              null,
              false,
            ),
          audioTracks =
            listOf(
              AudioTrackInfo(AudioTrackId(1), trackCodecOf("mp4a"), 48_000, 2, null, language = null, isDefault = true),
            ),
          isExportable = true,
        ),
      bed to
        MediaInfo(
          10.seconds,
          null,
          listOf(
            AudioTrackInfo(AudioTrackId(1), trackCodecOf("mp4a"), 48_000, 2, null, language = null, isDefault = true),
          ),
          true,
        ),
    )

  private fun lowered(
    composition: Composition,
    tag: Int = 1,
    remaining: PictureOrientation = PictureOrientation.ofExif(tag),
  ): LoweredExport<Invocation> {
    val ask = Ask(ExportSpec(frameRate = FrameRate.of(RATE)), DEVICE, infos(tag), undecodable = emptyMap())
    val stills =
      planner.stillAsksOf(composition, ask).associateWith {
        ReadStill(
          ImageSource.ofBytes(OrientedPictures.png()),
          it.fit ?: FRAME,
          if (it.fit ==
            null
          ) {
            remaining
          } else {
            PictureOrientation.Normal
          },
        )
      }
    return planner.lower(composition, ask, stills = stills)
  }

  private fun invocationOf(lowering: LoweredExport<Invocation>): Invocation =
    withClue("the edit was refused: ${lowering.verdict}") { lowering.graph.shouldNotBeNull() }

  private fun lone(vararg effects: dev.jordond.filmstrip.effect.EffectSpec): Composition =
    Composition(listOf(Track(listOf(Clip(photo, effects = effects.toList())))))

  @Test
  fun `a still opens as an image at the output rate and the graph repeats it`() {
    val invocation = invocationOf(lowered(lone()))
    val input = invocation.inputs.single()

    input.source.shouldBeInstanceOf<InputSource.OfImage>()
    val command =
      invocation.arguments(TOOLCHAIN, FfmpegConfig(), listOf("/scratch/still.png"), emptyList(), "/out.mp4")
    command shouldContain "-noautorotate"
    command shouldContain "-framerate"
    command shouldNotContain "-loop"
    invocation.filterGraph shouldContain "loop=loop=-1:size=1:start=0"
  }

  @Test
  fun `a still carries the turn the read left for every orientation`() {
    for (orientation in PictureOrientation.entries) {
      val lowering = lowered(lone(Crop(AspectRatio.Square, Fit.Contain)), tag = orientation.exif)
      val graph = invocationOf(lowering).filterGraph
      val nodes = orientationNodes(orientation).render()

      withClue("$orientation") {
        if (nodes.isEmpty()) graph shouldNotContain "hflip" else graph shouldContain nodes
      }
    }
  }

  @Test
  fun `a lone still is never a seek window`() {
    val invocation = invocationOf(lowered(lone()))

    invocation.seekBase.shouldBeNull()
    val preview =
      invocation.previewArguments(TOOLCHAIN, FfmpegConfig(), listOf("/scratch/still.png"), emptyList(), 1.seconds)
    preview shouldNotContain "-ss"
  }

  @Test
  fun `a still on an audio track opens no input`() {
    val composition =
      Composition(
        listOf(
          Track(listOf(Clip(video))),
          Track(listOf(Clip(photo)), content = TrackContent.Audio),
        ),
      )

    val invocation = invocationOf(lowered(composition))

    invocation.inputs.filter { it.source is InputSource.OfImage }.shouldBeEmpty()
  }

  @Test
  fun `a looping track of a still plans no concat list`() {
    val composition =
      Composition(
        listOf(
          Track(listOf(Clip(photo)), looping = true),
          Track(listOf(Clip(bed)), content = TrackContent.Audio),
        ),
      )

    val negotiated = negotiatedOf(lowered(composition))

    negotiated.loopedAsks().shouldBeEmpty()
  }

  @Test
  fun `a still with no effect is read at the size it is drawn and one with a crop at its stored size`() {
    val ask = Ask(ExportSpec(frameRate = FrameRate.of(RATE)), DEVICE, infos(), undecodable = emptyMap())

    val plain = planner.stillAsksOf(lone(), ask).single()
    val cropped = planner.stillAsksOf(lone(Crop(AspectRatio.Square, Fit.Contain)), ask).single()

    plain.fit shouldBe FRAME
    cropped.fit.shouldBeNull()
  }

  @Test
  fun `a still beside a dissolve pads one frame past its slots`() {
    val joined = Clip(photo, transitionIn = Transition(TransitionKind.Dissolve, 500.milliseconds))
    val composition = Composition(listOf(Track(listOf(Clip(video), joined))))

    val lowering = lowered(composition)
    val negotiated = negotiatedOf(lowering)
    val clip =
      negotiated.tracks
        .single()
        .clips
        .last()
    val slots = clip.pictureSlots(FrameRate.of(RATE))
    val graph = invocationOf(lowering).filterGraph

    graph shouldContain "trim=end=${formatEnd(clip.end + 1.seconds / RATE)}"
    slots shouldBeGreaterThan 0L
  }

  @Test
  fun `a still shown twice shares one read and splits it`() {
    val composition = Composition(listOf(Track(listOf(Clip(photo), Clip(photo)))))

    val invocation = invocationOf(lowered(composition))

    invocation.inputs.filter { it.source is InputSource.OfImage } shouldHaveSize 1
    invocation.filterGraph shouldContain "split"
  }

  @Test
  fun `the limits of every read still are reported once as adjustments`() {
    val clamp = Degradation(DegradationReason.ResolutionClamped, "The picture was decoded smaller.")
    val reads =
      listOf(
        ReadStill(photo.image, FRAME, PictureOrientation.Normal, listOf(clamp)),
        ReadStill(photo.image, FRAME, PictureOrientation.Normal, listOf(clamp)),
        ReadStill(photo.image, FRAME, PictureOrientation.Normal),
      )

    val adjustments = reads.limitAdjustments()

    adjustments.map { it.message } shouldBe listOf(clamp.message)
    adjustments.single().kind shouldBe AdjustmentKind.EffectApproximated
  }

  @Test
  fun `a toolchain without the loop or sidedata filter refuses a still by name`() {
    for (missing in listOf("loop", "sidedata")) {
      val bare =
        Toolchain(
          ffmpeg = "ffmpeg",
          ffprobe = "ffprobe",
          version = FfmpegVersion("ffmpeg version 9.0.1", 9, 0),
          filters = CATALOGUE_FILTERS + setOf("loop", "sidedata") - missing,
          encoders = setOf("libx264", "aac"),
        )
      val ask = Ask(ExportSpec(frameRate = FrameRate.of(RATE)), DEVICE, infos(), undecodable = emptyMap())
      val composition = lone()
      val stills =
        planner.stillAsksOf(composition, ask).associateWith { ReadStill(photo.image, FRAME, PictureOrientation.Normal) }

      val lowering = FfmpegPlanner(bare, listOf(BuiltInEffectResolver())).lower(composition, ask, stills = stills)

      val reason =
        lowering.verdict
          .shouldBeInstanceOf<Verdict.Incapable>()
          .reasons
          .single()
      reason.shouldBeInstanceOf<FilmstripError.ToolchainMissing>().message shouldContain missing
    }
  }

  private fun negotiatedOf(lowering: LoweredExport<Invocation>): ResolvedComposition =
    withClue("the edit was refused: ${lowering.verdict}") { lowering.export.composition.shouldNotBeNull() }

  private fun formatEnd(time: Duration): String =
    dev.jordond.filmstrip.ffmpeg.internal.lowering
      .formatSeconds(time.inWholeMicroseconds / MICROS)

  private companion object {
    const val RATE = 25
    const val MICROS = 1_000_000.0
    val FRAME = Size(1920, 1080)

    val DEVICE =
      DeviceCapabilities(
        video =
          listOf(
            VideoEncoderCapability(
              codec = VideoCodec.H264,
              encoderName = "libx264",
              maxSize = Size(7680, 4320),
              minSize = Size(2, 2),
              maxFrameRate = null,
              maxBitrate = null,
              isHardwareAccelerated = false,
              sizeAlignment = 2,
            ),
          ),
        audio = listOf(AudioEncoderCapability(AudioCodec.Aac, listOf(44_100, 48_000), 8)),
        supportsHdrEncoding = false,
        concurrentSessionBudget = null,
      )

    val TOOLCHAIN =
      Toolchain(
        ffmpeg = "ffmpeg",
        ffprobe = "ffprobe",
        version = FfmpegVersion("ffmpeg version 9.0.1", 9, 0),
        filters = CATALOGUE_FILTERS + setOf("blend", "loop", "sidedata"),
        encoders = setOf("libx264", "aac"),
      )
  }
}
