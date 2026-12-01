package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.effect.AuxInput
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.ffmpeg.internal.lowering.GraphLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.OVERLAY_ALPHA
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.copy.CopyPacket
import dev.jordond.filmstrip.transform.internal.copy.CopyPrefix
import dev.jordond.filmstrip.transform.internal.copy.copyPrefixOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.videoSlotsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

// GraphLowering is exercised directly, on a hand-built ResolvedComposition, so a fit and a fill
// can be asserted on without a toolchain to gate them or a full composition to negotiate.
class GraphLoweringTest : GraphLoweringCase() {
  // overlay writes 8-bit yuv420 unless it is asked not to, so any overlay left at that default takes
  // a kept 10-bit grade down and back up on its way to the encoder. Nothing about the exported file
  // says it happened, so every overlay the backend can emit is checked rather than just the one the
  // fill flatten adds.
  @Test
  fun `every overlay on a kept grade leaves the depth its inputs arrived at alone`() {
    overlaysOf(hdrTransfer = HdrTransfer.Pq).forEach { it shouldContain "format=auto" }
  }

  // Under auto an 8-bit 4:2:0 frame is taken to RGB to meet the picture and back again, and the scaler truncates
  // both ways, so every overlay on such a frame blends in its planes instead.
  @Test
  fun `every overlay on an eight bit frame blends in its own planes`() {
    overlaysOf(hdrTransfer = null).forEach { it shouldContain "format=yuv420" }
  }

  // overlay in yuv420 lands an odd position on the even pixel below it, so the graph says where the picture lands.
  @Test
  fun `an overlay merge on an eight bit frame is placed on the chroma grid`() {
    val odd =
      fragmentEffect(
        FilterFragment(
          auxInputs = listOf(AuxInput(ImageSource.of("/logo.png"))),
          merge = FilterNode("overlay@mark", "x" to "43", "y" to "7", "eof_action" to "pass"),
        ),
      )

    val eightBit = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(odd))
    val kept = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(odd), hdrTransfer = HdrTransfer.Hlg)

    eightBit shouldContain "overlay@mark=x=42:y=6:eof_action=pass:format=yuv420"
    kept shouldContain "overlay@mark=x=43:y=7:eof_action=pass:format=auto"
  }

  // ffmpeg 9.0's auto follows a frame's premultiplied tag into a blend that drops an opaque texel's luma, so every
  // overlay states straight, a merge that names its own alpha included.
  @Test
  fun `every overlay blends straight alpha`() {
    val premultiplied =
      fragmentEffect(
        FilterFragment(
          auxInputs = listOf(AuxInput(ImageSource.of("/logo.exr"))),
          merge = FilterNode("overlay@mark", "x" to "0", "y" to "0", "alpha" to "premultiplied"),
        ),
      )

    (overlaysOf(hdrTransfer = null) + overlaysOf(hdrTransfer = HdrTransfer.Pq)).forEach {
      it shouldContain "alpha=$OVERLAY_ALPHA"
    }
    val merged = graphFor(fill = Fill.Solid(0), compositionEffects = listOf(premultiplied))
    merged shouldContain "overlay@mark=x=0:y=0:format=yuv420:alpha=$OVERLAY_ALPHA"
    merged shouldNotContain "premultiplied"
  }

  // Every overlay the solid flatten, the blurred tail and a composition overlay write.
  private fun overlaysOf(hdrTransfer: HdrTransfer?): List<String> {
    val effects = listOf(compositionEffect(), logoOverlay())
    val tall = Size(1080, 1920)
    val graphs =
      listOf(
        graphFor(fill = Fill.Solid(0xFFFF0000.toInt()), compositionEffects = effects, hdrTransfer = hdrTransfer),
        graphFor(fill = Fill.Blurred(), output = tall, hdrTransfer = hdrTransfer),
        graphFor(fill = Fill.Blurred(), output = tall, compositionEffects = effects, hdrTransfer = hdrTransfer),
      )

    return graphs.flatMap { graph ->
      Regex("""overlay=[^,;\[\]]*""").findAll(graph).map { it.value }.toList().also { overlays ->
        withClue("no overlay in $graph") { overlays.isNotEmpty() shouldBe true }
      }
    }
  }

  // A node names its file by placeholder, and only the invocation carries the bytes, so a fragment
  // whose sidecar is dropped on the way through reaches ffmpeg naming a file nobody wrote. Both
  // scopes are checked, because they are gathered on two separate lines.
  @Test
  fun `gathers the files an effect's nodes name, from either scope`() {
    val sidecar = Sidecar(CUBE.encodeToByteArray(), "cube")
    val composition = invocationFor(fill = Fill.Solid(0), compositionEffects = listOf(gradeEffect(sidecar)))
    val clip = invocationFor(fill = Fill.Solid(0), clipEffects = listOf(gradeEffect(sidecar)))

    composition.sidecars shouldBe listOf(sidecar)
    composition.filterGraph shouldContain "lut3d=file=${sidecar.placeholder}"
    clip.sidecars shouldBe listOf(sidecar)
    clip.filterGraph shouldContain "lut3d=file=${sidecar.placeholder}"
  }

  // Two clips carrying the same grade lower to the same file, and a placeholder names its contents,
  // so the one path serves both references.
  @Test
  fun `writes one file for a grade two effects share`() {
    val sidecar = Sidecar(CUBE.encodeToByteArray(), "cube")
    val invocation =
      invocationFor(
        fill = Fill.Solid(0),
        compositionEffects = listOf(gradeEffect(sidecar)),
        clipEffects = listOf(gradeEffect(sidecar)),
      )

    invocation.sidecars shouldBe listOf(sidecar)
  }

  // A copy runs no graph, so the only place a trim can land is the input's own bounds. Without
  // them ffmpeg would remux the whole source and the window would disappear silently.
  @Test
  fun `a windowed copy carries the clip's bounds onto its input`() {
    val clip = trimmedClip()

    val input = copyInvocationFor(clip).inputs.single()

    input.startSeconds shouldBe clip.start.toDouble(DurationUnit.SECONDS)
    input.durationSeconds shouldBe clip.sourceDuration.toDouble(DurationUnit.SECONDS)
  }

  // Nothing is windowed away, so bounds would only ask ffmpeg to trim the container to the length
  // it already has, and a rounded one at that.
  @Test
  fun `an untrimmed copy carries no bounds at all`() {
    val clip = trimmedClip(start = Duration.ZERO, end = SOURCE_LENGTH)

    val input = copyInvocationFor(clip).inputs.single()

    input.startSeconds shouldBe null
    input.durationSeconds shouldBe null
  }

  // Only the start moved, so the copy runs to the source's own end and asking for a length would
  // clip the tail by however far the trim start was rounded.
  @Test
  fun `a copy trimmed only at the front seeks without bounding its length`() {
    val clip = trimmedClip(end = SOURCE_LENGTH)

    val input = copyInvocationFor(clip).inputs.single()

    input.startSeconds shouldBe clip.start.toDouble(DurationUnit.SECONDS)
    input.durationSeconds shouldBe null
  }

  // The input bound ends the audio, and the video stops on the packet count every frame on the grid needs. The frame on
  // the grid's last slot decodes behind two references presented past it, so the count runs two past the slots.
  @Test
  fun `a copy ending before its source stops its video on the packets the grid needs`() {
    val clip = trimmedClip(end = TRIM_START + 200.milliseconds)
    val packets = reorderedPackets(from = TRIM_START, frames = 12)

    val invocation = copyInvocationFor(clip, packets)

    val rate = invocation.output.frameRate
    val slots = videoSlotsOf(clip.sourceDuration, rate)
    val expected = copyPrefixOf(packets, clip.start, slots, rate).shouldBeInstanceOf<CopyPrefix.Packets>().count
    withClue("the grid was meant to end inside a reorder group") { (expected > slots).shouldBeTrue() }
    invocation.copyVideoPackets shouldBe expected
    val arguments = invocation.arguments(TOOLCHAIN, FfmpegConfig(), listOf("/a.mp4"), emptyList(), "/out.mp4")
    arguments[arguments.indexOf("-bsf:v") + 1] shouldBe "noise=drop=gte(n\\,$expected)"
  }

  // A copy that runs to the source's end has nothing past it to drop.
  @Test
  fun `a copy running to its source's end carries no packet count`() {
    val clip = trimmedClip(end = SOURCE_LENGTH)

    copyInvocationFor(clip, reorderedPackets(from = TRIM_START, frames = 12)).copyVideoPackets shouldBe null
  }

  // A looping track mixed with a longer one reads first, and the mix runs on to the longer track's end.
  @Test
  fun `a mix reads every track and runs as long as its longest`() {
    val looping = loopingTrack()
    val underlay = underlayTrack()
    withClue("the underlay has to outlast the loop to tell them apart") {
      (underlay.duration > looping.duration) shouldBe true
    }

    val graph = loopingInvocationFor(looping, underlay).filterGraph

    graph shouldNotContain "anullsrc"
    graph shouldContain "[at0][ad1]amix=inputs=2:duration=longest:"
  }

  /**
   * An audio-only track that opens after the loop does and ends after it too.
   */
  private fun underlayTrack(): ResolvedTrack {
    val clip = loopedClip(start = Duration.ZERO, length = UNDERLAY_LENGTH, offset = UNDERLAY_START, sourceIndex = 0)
    return ResolvedTrack(content = TrackContent.Audio, looping = false, start = UNDERLAY_START, clips = listOf(clip))
  }

  private fun gradeEffect(sidecar: Sidecar): ResolvedEffect =
    ResolvedEffect(
      specId = EffectId("test.grade"),
      effect =
        PlatformEffect(
          FilterFragment(
            chain = listOf(FilterNode("lut3d", "file" to sidecar.placeholder)),
            sidecars = listOf(sidecar),
          ),
        ),
      stage = EffectStage.Color,
    )

  /**
   * A clip windowed inside a longer source, so neither bound sits on an end the lowering could hit
   * by ignoring one of them.
   */
  private fun trimmedClip(
    start: Duration = TRIM_START,
    end: Duration = TRIM_END,
    speed: Double = 1.0,
  ): ResolvedClip =
    ResolvedClip(
      source = source,
      info =
        MediaInfo(
          duration = SOURCE_LENGTH,
          video =
            VideoTrackInfo(
              codedSize = Size(1920, 1080),
              displaySize = Size(1920, 1080),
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
      start = start,
      end = end,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, outputLengthOf(end - start, speed)),
      startsAtKeyFrame = true,
      span = TimeRange.of(Duration.ZERO, outputLengthOf(end - start, speed)),
      sourceIndex = 0,
      speed = speed,
    )

  // A sync sample at [from], then groups of four in the order x264 writes them with two B-frames.
  private fun reorderedPackets(
    from: Duration,
    frames: Int,
  ): List<CopyPacket> {
    val order =
      listOf(0) + (1 until frames).chunked(4).flatMap { if (it.size < 4) it else listOf(it[3], it[1], it[0], it[2]) }
    return order.map { CopyPacket(from + it.seconds / 30, key = it == 0) }
  }

  private fun copyInvocationFor(
    clip: ResolvedClip,
    packets: List<CopyPacket>? = null,
  ): Invocation {
    val output = Size(1920, 1080)
    val negotiated =
      ResolvedComposition(
        tracks =
          listOf(
            ResolvedTrack(
              content = TrackContent.AudioAndVideo,
              looping = false,
              start = Duration.ZERO,
              clips = listOf(clip),
            ),
          ),
        compositionEffects = emptyList(),
        output =
          OutputFormat(
            size = output,
            videoCodec = VideoCodec.H264,
            audioCodec = AudioCodec.Aac,
            bitrate = null,
            frameRate = FrameRate.of(30),
            audioFormat = null,
            keyFrameSpacing = null,
            audioBitrate = null,
            container = Container.Mp4,
          ),
        layoutSize = output,
        fill = Fill.Black,
        duration = clip.sourceDuration,
        hdr = ResolvedHdr.Keep,
        hdrTransfer = null,
        path = ExportPath.Copy,
        audio = AudioSpec.Keep,
        adjustments = emptyList(),
        encoderName = null,
      )

    val count = packets?.let { negotiated.copyPrefixOf(it).shouldBeInstanceOf<CopyPrefix.Packets>().count }
    return GraphLowering(negotiated, hdrPixelFormat = null, copyVideoPackets = count).build()
  }

  private companion object {
    // An audio-only track opening inside the loop's first pass and running past the loop's end.
    val UNDERLAY_START = 700.milliseconds
    val UNDERLAY_LENGTH = 4_600.milliseconds

    // The header of the smallest table this backend writes, standing in for the file an effect brings.
    const val CUBE = "LUT_3D_SIZE 2"
  }
}
