package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.transformer.EditedMediaItem
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.SMPTE_C_PRIMARIES
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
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
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * How a still lowers onto a media3 item.
 *
 * media3 asks three things of an image that it never asks of a video: a duration to hold it for, a
 * rate to hold it at, and a MIME type to choose its image loader by. Each of them is read off the
 * resolved clip here rather than decided in the backend, and none of it needs a decoder, so the
 * whole file runs on a host with `android.net.Uri` stubbed out.
 */
class Media3ImageItemTest {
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
  fun `a still is held for the span the plan resolved`() {
    val composition = composition(clip(span = 3.seconds))

    val item = composition.firstItem()

    item.durationUs shouldBe 3.seconds.inWholeMicroseconds
    item.mediaItem.localConfiguration
      .shouldNotBeNull()
      .imageDurationMs shouldBe 3.seconds.inWholeMilliseconds
  }

  // The trim is collapsed into the span before the plan is handed over, so a still whose span is
  // shorter than the length it declares is held for the span and clipped by nothing.
  @Test
  fun `a trimmed still is held for its span and carries no clipping configuration`() {
    val composition = composition(clip(declared = 10.seconds, span = 4.seconds))

    val item = composition.firstItem()

    item.durationUs shouldBe 4.seconds.inWholeMicroseconds
    item.mediaItem.localConfiguration
      .shouldNotBeNull()
      .imageDurationMs shouldBe 4.seconds.inWholeMilliseconds
    item.mediaItem.clippingConfiguration shouldBe MediaItem.ClippingConfiguration.UNSET
  }

  // media3 counts its own image duration in whole milliseconds, which is its limit. A still's slots
  // at 30 fps are never a whole number of them, so the field lands on the nearest, both ways. The
  // length the still is laid out by is the exact one either way.
  @Test
  fun `a still's slots round media3's own millisecond field to the nearest`() {
    val down = outputSlotTime(31, FrameRate.of(30))
    val up = outputSlotTime(32, FrameRate.of(30))

    val shorter = composition(clip(declared = down)).firstItem()
    val longer = composition(clip(declared = up)).firstItem()

    shorter.durationUs shouldBe down.inWholeMicroseconds
    shorter.mediaItem.localConfiguration
      .shouldNotBeNull()
      .imageDurationMs shouldBe 1033
    longer.durationUs shouldBe up.inWholeMicroseconds
    longer.mediaItem.localConfiguration
      .shouldNotBeNull()
      .imageDurationMs shouldBe 1067
  }

  // media3 rejects a zero on that field, which is what a slot shorter than a millisecond would round
  // down to, so the field is clamped to one.
  @Test
  fun `a still one slot shorter than a millisecond is lowered rather than rejected`() {
    val slot = outputSlotTime(1, FrameRate.of(SUB_MILLISECOND_RATE))

    val item = composition(clip(declared = slot), frameRate = FrameRate.of(SUB_MILLISECOND_RATE)).firstItem()

    item.durationUs shouldBe slot.inWholeMicroseconds
    item.mediaItem.localConfiguration
      .shouldNotBeNull()
      .imageDurationMs shouldBe 1
  }

  @Test
  fun `a clip with an hdr transfer gets no sd head whatever its source names`() {
    val video = videoClip(hdrTransfer = HdrTransfer.Pq)

    Media3ClipReads(emptyMap(), mapOf(video.source to SMPTE_C_PRIMARIES)).sdPrimariesOf(video) shouldBe null
  }

  @Test
  fun `a video source's sd primaries open its item in an export and a preview alike`() {
    val video = videoClip()
    val composition = composition(video, content = TrackContent.Video)
    val bounds = Media3ClipReads(emptyMap(), mapOf(video.source to SMPTE_C_PRIMARIES))

    val item =
      composition
        .toMedia3(bounds)
        .sequences
        .single()
        .editedMediaItems
        .single()

    item.effects.videoEffects.first() shouldBe SdPrimariesHead(SMPTE_C_PRIMARIES)
    composition
      .toMedia3Preview(bounds)
      .spans
      .single()
      .effects
      .first() shouldBe SdPrimariesHead(SMPTE_C_PRIMARIES)
  }

  @Test
  fun `a copy plan lowered for a preview opens its video item on the sd head`() {
    val video = videoClip()
    val composition = composition(video, content = TrackContent.Video, path = ExportPath.Copy)
    val bounds = Media3ClipReads(emptyMap(), mapOf(video.source to SMPTE_C_PRIMARIES))
    val preview = composition.toMedia3Preview(bounds)

    preview.spans.single().effects shouldBe listOf(SdPrimariesHead(SMPTE_C_PRIMARIES))
    preview
      .readbacksAt(listOf(IN_GAP), revision = 1)
      .shouldNotBeNull()
      .single()
      .span.effects shouldBe listOf(SdPrimariesHead(SMPTE_C_PRIMARIES))
  }

  @Test
  fun `a copy plan lowered for an export has no video effect`() {
    val video = videoClip()
    val composition = composition(video, content = TrackContent.Video, path = ExportPath.Copy)
    val bounds = Media3ClipReads(emptyMap(), mapOf(video.source to SMPTE_C_PRIMARIES))

    composition
      .toMedia3(bounds)
      .sequences
      .single()
      .editedMediaItems
      .single()
      .effects.videoEffects shouldBe emptyList()
  }

  @Test
  fun `a copied hdr clip lowered for a preview gets no sd head`() {
    val video = videoClip(hdrTransfer = HdrTransfer.Pq)
    val composition = composition(video, content = TrackContent.Video, path = ExportPath.Copy)
    val bounds = Media3ClipReads(emptyMap(), mapOf(video.source to SMPTE_C_PRIMARIES))

    composition
      .toMedia3Preview(bounds)
      .spans
      .single()
      .effects shouldBe emptyList()
  }

  // The rounded field never moves what comes after the still. A clip after one opens on its own
  // first slot, read in the middle of the timeline where the error would have piled up.
  @Test
  fun `the clip after a still opens on its own first slot`() {
    val still = clip(declared = outputSlotTime(31, FrameRate.of(30)))
    val after = videoClip(at = still.span.endExclusive!!)
    val composition = composition(still, after, content = TrackContent.Video)

    val spans = composition.toMedia3Preview(Media3ClipReads.None).spans

    spans[1].start shouldBe outputSlotTime(outputSlotsOf(after.span, FrameRate.of(30)).first, FrameRate.of(30))
  }

  // Read off the output rather than pinned to a number here, since the cadence a still is held at is
  // the one the whole composition is encoded at and the planner is what settles it.
  @Test
  fun `a still is held at the rate the output was resolved to`() {
    val composition = composition(clip(), frameRate = FrameRate.of(24))

    composition.firstItem().frameRate shouldBe composition.output.frameRate.wholeRateAtOrAbove
  }

  // Neither a cached copy of a byte buffer nor a content:// reference is guaranteed to carry a file
  // extension, and media3 falls back to guessing from one when the item names no type.
  @Test
  fun `the item names the format the still was read as`() {
    val composition = composition(clip(format = "png"))

    composition
      .firstItem()
      .mediaItem.localConfiguration
      .shouldNotBeNull()
      .mimeType shouldBe "image/png"
  }

  // A frame reader picks its path off this and nothing else, so a run of clips is laid out and the
  // photo in the middle of it is the one that has to come back marked.
  @Test
  fun `only the photo in a run of clips is marked a still`() {
    val composition = composition(videoClip(), clip(span = 3.seconds), videoClip(), content = TrackContent.Video)

    val spans = composition.toMedia3Preview(Media3ClipReads.None).spans

    spans.map { it.still } shouldBe listOf(false, true, false)
  }

  @Test
  fun `a still span covers the length the plan resolved for it`() {
    val composition = composition(videoClip(), clip(span = 3.seconds), videoClip(), content = TrackContent.Video)

    val photo = composition.toMedia3Preview(Media3ClipReads.None).spans[1]

    photo.start shouldBe 1.seconds
    photo.end shouldBe 4.seconds
    photo.covers(2.seconds + 500.milliseconds) shouldBe true
  }

  // The gap is laid as a transparent still, and a reader that skipped it fell through to the clip after it.
  @Test
  fun `a readback inside a leading gap draws the gap's still rather than the clip after it`() {
    val composition = composition(videoClip(at = 1.seconds), content = TrackContent.Video, trackStart = 1.seconds)
    val preview = composition.toMedia3Preview(Media3ClipReads.None)
    val clip = preview.spans.single()

    val (inGap, inClip) = preview.readbacksAt(listOf(IN_GAP, clip.start + IN_GAP), revision = 1).shouldNotBeNull()

    inGap.span.still shouldBe true
    inGap.span.start shouldBe Duration.ZERO
    inGap.span.end shouldBe clip.start
    inGap.span.item.localConfiguration
      .shouldNotBeNull()
      .mimeType shouldBe "image/png"
    inClip.span.still shouldBe false
    inClip.span.start shouldBe clip.start
    preview.spanAt(IN_GAP) shouldBe null
  }

  private fun ResolvedComposition.firstItem(): EditedMediaItem =
    toMedia3(Media3ClipReads.None)
      .sequences
      .first()
      .editedMediaItems
      .first()

  private fun composition(
    vararg clips: ResolvedClip,
    frameRate: FrameRate = FrameRate.of(30),
    content: TrackContent = TrackContent.AudioAndVideo,
    trackStart: Duration = Duration.ZERO,
    path: ExportPath = ExportPath.Transcode,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            content = content,
            looping = false,
            start = trackStart,
            clips = clips.toList(),
          ),
        ),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = Size(320, 180),
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = frameRate,
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = Size(320, 180),
      fill = Fill.Black,
      duration = clips.fold(trackStart) { total, clip -> total + clip.sourceDuration },
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = path,
    )

  /**
   * A still declared for [declared] and laid for [span], reported the way core's probe reports one.
   */
  private fun clip(
    declared: Duration = 3.seconds,
    span: Duration = declared,
    format: String = "jpeg",
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.Image(ImageSource.of("/fixtures/still.$format"), declared),
      info = imageMediaInfoOf(Size(640, 360), EXIF_ORIENTATION_NORMAL, format, declared),
      start = Duration.ZERO,
      end = span,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, span),
      startsAtKeyFrame = false,
      span = TimeRange.of(Duration.ZERO, span),
      sourceIndex = 0,
    )

  /**
   * A one second video clip, for the runs a still has to be told apart from.
   */
  private fun videoClip(
    at: Duration = Duration.ZERO,
    hdrTransfer: HdrTransfer? = null,
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.of("clip.mp4"),
      info =
        MediaInfo(
          duration = 1.seconds,
          video =
            VideoTrackInfo(
              codedSize = Size(640, 360),
              displaySize = Size(640, 360),
              rotationDegrees = 0,
              pixelAspectRatio = 1f,
              frameRate = FrameRate.of(30),
              codec = trackCodecOf("avc1"),
              bitDepth = 8,
              colorSpace = ColorSpace.Bt709,
              hdrTransfer = hdrTransfer,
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
      span = TimeRange.of(at, at + 1.seconds),
      sourceIndex = 0,
    )

  private companion object {
    // A rate whose one slot is shorter than a millisecond.
    const val SUB_MILLISECOND_RATE = 3_000

    // Halfway through a one second lead, and on the 30 fps grid.
    val IN_GAP = 500.milliseconds
  }
}
