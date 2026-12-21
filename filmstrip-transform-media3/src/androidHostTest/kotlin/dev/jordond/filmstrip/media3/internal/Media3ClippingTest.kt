package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.transformer.EditedMediaItem
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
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
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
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
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class Media3ClippingTest {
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
  fun `a snapped trim opens on a key frame and ends on the grid`() {
    val clip = clip(startsAtKeyFrame = true)
    val plan = composition(clip, ExportPath.Copy)
    val gridEnd = clip.start + outputSlotTime(plan.videoSlots, plan.output.frameRate)

    val clipping =
      plan
        .firstItem()
        .mediaItem.clippingConfiguration
        .shouldNotBeNull()

    withClue("the grid was meant to end away from the window's own end") { (gridEnd != clip.end) shouldBe true }
    clipping.startPositionUs shouldBe clip.start.inWholeMicroseconds
    clipping.endPositionUs shouldBe gridEnd.inWholeMicroseconds
    clipping.startsAtKeyFrame shouldBe true
  }

  @Test
  fun `a copy carries its audio in its own sequence to the window's end`() {
    val clip = clip(startsAtKeyFrame = true)
    val media3 = composition(clip, ExportPath.Copy).toMedia3OnDeviceRoute(Media3ClipReads.None)

    val (video, audio) = media3.sequences.map { it.editedMediaItems.single() }

    video.removeAudio shouldBe true
    audio.removeVideo shouldBe true
    audio.mediaItem.clippingConfiguration.startPositionUs shouldBe clip.start.inWholeMicroseconds
    audio.mediaItem.clippingConfiguration.endPositionUs shouldBe clip.end.inWholeMicroseconds
    media3.transmuxVideo shouldBe true
    media3.transmuxAudio shouldBe true
  }

  @Test
  fun `a copy without audio lays one sequence`() {
    val media3 =
      composition(
        clip(startsAtKeyFrame = true),
        ExportPath.Copy,
        AudioCodec.None,
      ).toMedia3OnDeviceRoute(Media3ClipReads.None)

    media3.sequences.size shouldBe 1
    media3.transmuxVideo shouldBe false
  }

  @Test
  fun `an unsnapped trim opens its video on the cut and carries the exact window on its audio`() {
    val clip = clip(startsAtKeyFrame = false)
    val plan = composition(clip, ExportPath.Transcode)

    val (video, audio) =
      plan.toMedia3OnDeviceRoute(Media3ClipReads.None).sequences.map {
        (
          it.editedMediaItems
            .single()
            .mediaItem.clippingConfiguration
        ).shouldNotBeNull()
      }

    video.startPositionUs shouldBe clip.start.inWholeMicroseconds
    video.endPositionUs shouldBe clip.gridEndUs(plan.output.frameRate)
    video.startsAtKeyFrame shouldBe false
    audio.startPositionUs shouldBe clip.start.inWholeMicroseconds
    audio.endPositionUs shouldBe clip.end.inWholeMicroseconds
    audio.startsAtKeyFrame shouldBe false
  }

  @Test
  fun `an untrimmed clip on the copy path carries no clipping configuration`() {
    val clip = clip(start = Duration.ZERO, end = SOURCE_LENGTH, startsAtKeyFrame = true)

    val item = composition(clip, ExportPath.Copy).firstItem()

    item.mediaItem.clippingConfiguration shouldBe MediaItem.ClippingConfiguration.UNSET
  }

  private fun ResolvedClip.gridEndUs(rate: FrameRate): Long {
    val slots = outputSlotsOf(span, rate)
    val length = outputSlotTime(slots.last + 1, rate) - outputSlotTime(slots.first, rate)
    return minOf(start + length, end).inWholeMicroseconds
  }

  private fun ResolvedComposition.firstItem(): EditedMediaItem =
    toMedia3OnDeviceRoute(Media3ClipReads.None)
      .sequences
      .first()
      .editedMediaItems
      .first()

  private fun composition(
    clip: ResolvedClip,
    path: ExportPath,
    audioCodec: AudioCodec = AudioCodec.Aac,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            content = TrackContent.AudioAndVideo,
            looping = false,
            start = Duration.ZERO,
            clips = listOf(clip),
            layer = null,
          ),
        ),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = Size(640, 360),
          videoCodec = VideoCodec.H264,
          audioCodec = audioCodec,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = Size(640, 360),
      fill = Fill.Black,
      duration = clip.sourceDuration,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = path,
    )

  private fun clip(
    start: Duration = TRIM_START,
    end: Duration = TRIM_END,
    startsAtKeyFrame: Boolean,
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.ofPath("clip.mp4"),
      info =
        MediaInfo(
          duration = SOURCE_LENGTH,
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
              hdrTransfer = null,
              bitrate = null,
              hasAlpha = false,
            ),
          audioTracks =
            listOf(
              AudioTrackInfo(
                id = AudioTrackId(1),
                codec = trackCodecOf("mp4a"),
                sampleRate = 48_000,
                channelCount = 2,
                bitrate = null,
                language = null,
                isDefault = true,
              ),
            ),
          isExportable = true,
        ),
      start = start,
      end = end,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, end - start),
      startsAtKeyFrame = startsAtKeyFrame,
      span = TimeRange.of(Duration.ZERO, end - start),
      sourceIndex = 0,
      lane = 0,
    )

  private companion object {
    val SOURCE_LENGTH = 12.seconds

    val TRIM_START = 4_500.milliseconds + 250.microseconds
    val TRIM_END = 7_250.milliseconds + 750.microseconds
  }
}
