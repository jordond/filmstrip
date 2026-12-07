package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.avfoundation.internal.laidClip
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ChainSnapshotTest {
  @Test
  fun `the transfer only reaches the encoder when the grade is kept`() {
    snapshot(encodesHdr = true).encodedTransfer shouldBe HdrTransfer.Pq
    snapshot(encodesHdr = false).encodedTransfer shouldBe null
    snapshot(encodesHdr = false).transfer shouldBe HdrTransfer.Pq
  }

  @Test
  fun `the composition span runs from zero to the composition's end`() {
    snapshot(encodesHdr = false).compositionSpan shouldBe TimeRange.of(Duration.ZERO, DURATION)
  }

  @Test
  fun `a composition effect measures the output frame on both sides`() {
    val attributes = snapshot(encodesHdr = false).compositionAttributes

    attributes.inputSize shouldBe OUTPUT
    attributes.outputSize shouldBe OUTPUT
    attributes.layoutSize shouldBe LAYOUT
    attributes.span shouldBe TimeRange.of(Duration.ZERO, DURATION)
  }

  @Test
  fun `the attributes follow the grade reaching the encoder`() {
    val kept = snapshot(encodesHdr = true)
    val mapped = snapshot(encodesHdr = false)

    kept.compositionAttributes.colorSpace shouldBe ColorSpace.Bt2020
    kept.compositionAttributes.hdrTransfer shouldBe HdrTransfer.Pq
    mapped.compositionAttributes.colorSpace shouldBe ColorSpace.Bt709
    mapped.compositionAttributes.hdrTransfer shouldBe null
  }

  @Test
  fun `the frame rate is the output's own`() {
    snapshot(encodesHdr = false, frameRate = FrameRate.of(24)).compositionAttributes.frameRate shouldBe FrameRate.of(24)
  }

  @Test
  fun `a swap over the same lay is taken and one that moves a span or a transition is refused`() {
    val laid = chainOf(stillClip(Duration.ZERO, LENGTH))

    laid.takesParametersOf(resolved(FrameRate.of(30), listOf(stillClip(Duration.ZERO, LENGTH)))) shouldBe true
    laid.takesParametersOf(
      resolved(FrameRate.of(30), listOf(stillClip(Duration.ZERO, LENGTH, transitionIn = EDGE))),
    ) shouldBe false
    laid.takesParametersOf(
      resolved(FrameRate.of(30), listOf(stillClip(Duration.ZERO, LENGTH, transitionOut = EDGE))),
    ) shouldBe false
  }

  @Test
  fun `a swap that moves a span without changing its length is refused`() {
    val laid = chainOf(stillClip(Duration.ZERO, LENGTH))

    laid.takesParametersOf(resolved(FrameRate.of(30), listOf(stillClip(LENGTH, LENGTH)))) shouldBe false
  }

  @Test
  fun `a swap that moves a transition window is refused`() {
    val laid = chainOf(stillClip(Duration.ZERO, LENGTH, transitionIn = EDGE))

    laid.takesParametersOf(
      resolved(FrameRate.of(30), listOf(stillClip(Duration.ZERO, LENGTH, transitionIn = EDGE))),
    ) shouldBe true
    laid.takesParametersOf(
      resolved(FrameRate.of(30), listOf(stillClip(Duration.ZERO, LENGTH, transitionIn = LATER_EDGE))),
    ) shouldBe false
  }

  @Test
  fun `a chain refuses to be built over a copy plan that carries a transition`() {
    val carried =
      resolved(FrameRate.of(30), listOf(stillClip(Duration.ZERO, LENGTH, transitionIn = EDGE)), ExportPath.Copy)

    assertFailsWith<IllegalStateException> { CoreImageChain(carried, spansOf(carried), encodesHdr = false) }
  }

  @Test
  fun `inside a window the snapshot answers both sides and outside it one`() {
    val laid = overlappedSnapshot(stillClip(Duration.ZERO, 1.seconds), stillClip(600.milliseconds, 1.seconds))

    laid.spansAt(800.milliseconds).map { it.start } shouldBe listOf(Duration.ZERO, 600.milliseconds)
    laid.spansAt(300.milliseconds).map { it.start } shouldBe listOf(Duration.ZERO)
    laid.spansAt(1_300.milliseconds).map { it.start } shouldBe listOf(600.milliseconds)
    laid.spansAt(1_700.milliseconds) shouldBe emptyList()
  }

  @Test
  fun `a video owns the overlap with a still on either side and the later of two like clips does`() {
    val still = stillClip(600.milliseconds, 1.seconds)
    val outgoingVideo = overlappedSnapshot(videoClip(Duration.ZERO, 1.seconds), still)
    val outgoingStill = overlappedSnapshot(stillClip(Duration.ZERO, 1.seconds), videoClip(600.milliseconds, 1.seconds))
    val stills = overlappedSnapshot(stillClip(Duration.ZERO, 1.seconds), still)

    outgoingVideo.ownerAt(800.milliseconds) shouldBeSameInstanceAs outgoingVideo.spans[0]
    outgoingStill.ownerAt(800.milliseconds) shouldBeSameInstanceAs outgoingStill.spans[1]
    stills.ownerAt(800.milliseconds) shouldBeSameInstanceAs stills.spans[1]
    stills.ownerAt(300.milliseconds) shouldBeSameInstanceAs stills.spans[0]
    stills.ownerAt(1_700.milliseconds) shouldBe null
  }

  @Test
  fun `a last clip dissolved into that also fades out answers one side in its tail`() {
    val into = clipEdge(600.milliseconds, 1_000.milliseconds, 18L..29L)
    val laid =
      overlappedSnapshot(
        stillClip(Duration.ZERO, 1.seconds),
        stillClip(600.milliseconds, 1_400.milliseconds, transitionIn = into, transitionOut = EDGE_OUT),
      )
    val last = laid.spans[1]

    laid.spansAt(800.milliseconds).size shouldBe 2
    laid.spansAt(1_800.milliseconds).single() shouldBeSameInstanceAs last
    laid.ownerAt(1_800.milliseconds) shouldBeSameInstanceAs last
  }

  private fun overlappedSnapshot(vararg clips: ResolvedClip): ChainSnapshot {
    val laid = resolved(FrameRate.of(30), clips.toList())
    return ChainSnapshot(laid, spansOf(laid), encodesHdr = false)
  }

  private fun videoClip(
    start: Duration,
    length: Duration,
  ): ResolvedClip = laidClip(MediaSource.ofPath("/filmstrip/does-not-exist.mp4"), start, length)

  private fun clipEdge(
    from: Duration,
    to: Duration,
    slots: LongRange,
  ): ResolvedTransition =
    ResolvedTransition(
      kind = TransitionKind.Dissolve,
      window = TimeRange.of(from, to),
      slots = slots,
      easing = Easing.Linear,
      partner = TransitionPartner.Clip(0),
    )

  private fun chainOf(clip: ResolvedClip): CoreImageChain {
    val laid = resolved(FrameRate.of(30), listOf(clip))
    return CoreImageChain(laid, spansOf(laid), encodesHdr = false)
  }

  private fun spansOf(resolved: ResolvedComposition): List<ClipSpan> =
    resolved.tracks.single().clips.map {
      it.spanning(
        start = it.span.start,
        end = checkNotNull(it.span.endExclusive),
        rotationDegrees = 0,
        outputSize = OUTPUT,
        layoutSize = LAYOUT,
        hdrTransfer = null,
        heldFrom = null,
        sdColor = null,
      )
    }

  private fun stillClip(
    start: Duration,
    length: Duration,
    transitionIn: ResolvedTransition? = null,
    transitionOut: ResolvedTransition? = null,
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.Image(PHOTO, length),
      info = imageMediaInfoOf(OUTPUT, EXIF_ORIENTATION_NORMAL, "png", length),
      start = Duration.ZERO,
      end = length,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, length),
      startsAtKeyFrame = false,
      span = TimeRange.of(start, start + length),
      sourceIndex = 0,
      lane = 0,
      transitionIn = transitionIn,
      transitionOut = transitionOut,
    )

  private fun snapshot(
    encodesHdr: Boolean,
    frameRate: FrameRate = FrameRate.of(30),
  ): ChainSnapshot = ChainSnapshot(resolved(frameRate), spans = emptyList(), encodesHdr = encodesHdr)

  private fun resolved(
    frameRate: FrameRate,
    clips: List<ResolvedClip> = emptyList(),
    path: ExportPath = ExportPath.Transcode,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        if (clips.isEmpty()) {
          emptyList()
        } else {
          listOf(
            ResolvedTrack(
              TrackContent.AudioAndVideo,
              looping = false,
              start = Duration.ZERO,
              clips = clips,
              layer = null,
            ),
          )
        },
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = OUTPUT,
          videoCodec = VideoCodec.Hevc,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = frameRate,
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = LAYOUT,
      fill = Fill.Black,
      duration = DURATION,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = if (clips.isEmpty()) HdrTransfer.Pq else null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = path,
    )

  private companion object {
    val INPUT = Size(800, 600)
    val OUTPUT = Size(640, 360)
    val LAYOUT = Size(1280, 720)
    val DURATION = 3.seconds
    val LENGTH = 1.seconds
    val PHOTO = ImageSource.ofPath("/filmstrip/does-not-exist.png")
    val EDGE =
      ResolvedTransition(
        kind = TransitionKind.Dissolve,
        window = TimeRange.of(Duration.ZERO, 400.milliseconds),
        slots = 0L..11L,
        easing = Easing.Linear,
        partner = TransitionPartner.Colour(ArgbColor.Black),
      )
    val EDGE_OUT =
      ResolvedTransition(
        kind = TransitionKind.Dissolve,
        window = TimeRange.of(1_600.milliseconds, 2.seconds),
        slots = 48L..59L,
        easing = Easing.Linear,
        partner = TransitionPartner.Colour(ArgbColor.Black),
      )
    val LATER_EDGE =
      ResolvedTransition(
        kind = TransitionKind.Dissolve,
        window = TimeRange.of(Duration.ZERO, 500.milliseconds),
        slots = 0L..14L,
        easing = Easing.Linear,
        partner = TransitionPartner.Colour(ArgbColor.Black),
      )
  }
}
