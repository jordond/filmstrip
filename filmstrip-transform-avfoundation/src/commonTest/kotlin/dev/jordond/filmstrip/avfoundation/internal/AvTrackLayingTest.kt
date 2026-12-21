package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.avfoundation.fixture
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.containerExtensionOf
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.test.runTest
import platform.AVFoundation.AVCompositionTrackSegment
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMutableComposition
import platform.AVFoundation.AVMutableCompositionTrack
import platform.AVFoundation.addMutableTrackWithMediaType
import platform.AVFoundation.segments
import platform.AVFoundation.timeRange
import platform.CoreMedia.CMTimeRangeGetEnd
import platform.CoreMedia.kCMPersistentTrackID_Invalid
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AvTrackLayingTest {
  private val leases = SourceLeases()

  @AfterTest
  fun giveBackClaims() {
    leases.close()
  }

  @Test
  fun `an audio track lays each clip over exactly its planned span`() =
    runTest {
      val source = MediaSource.ofPath(fixture(CLIP))
      val track = laidTrack(TrackContent.Audio, OFF_GRID, source to 700.milliseconds, source to 450.milliseconds)
      val media = mediaTrack(AVMediaTypeAudio)

      val placements =
        track.layOnto(
          media,
          AVMediaTypeAudio,
          AssetCache(leases),
          frameRate = FrameRate.of(RATE),
          onGrid = false,
        )

      placements.map { it.start to it.end } shouldBe
        listOf(OFF_GRID to OFF_GRID + 700.milliseconds, OFF_GRID + 700.milliseconds to OFF_GRID + 1_150.milliseconds)
      placements.forEach { it.heldFrom shouldBe null }
    }

  @Test
  fun `a video track on the grid opens and closes each clip on its slots`() =
    runTest {
      val source = MediaSource.ofPath(fixture(CLIP))
      val track =
        laidTrack(TrackContent.AudioAndVideo, OFF_GRID, source to 700.milliseconds, source to 450.milliseconds)

      val placements =
        track.layOnto(
          mediaTrack(AVMediaTypeVideo),
          AVMediaTypeVideo,
          AssetCache(leases),
          FrameRate.of(RATE),
          onGrid = true,
        )

      placements.first().start shouldBe slotTime(OFF_GRID)
      placements[0].end shouldBe placements[1].start
      placements[0].end shouldBe slotTime(OFF_GRID + 700.milliseconds)
      placements[1].end shouldBe slotTime(OFF_GRID + 1_150.milliseconds)
    }

  @Test
  fun `a clip covering no slot on the grid takes no placement`() =
    runTest {
      val source = MediaSource.ofPath(fixture(CLIP))
      val track =
        laidTrack(
          TrackContent.AudioAndVideo,
          Duration.ZERO,
          source to 1.seconds,
          source to 10.milliseconds,
          source to 1.seconds,
        )

      val placements =
        track.layOnto(
          mediaTrack(AVMediaTypeVideo),
          AVMediaTypeVideo,
          AssetCache(leases),
          FrameRate.of(RATE),
          onGrid = true,
        )

      placements.map { it.clip } shouldBe listOf(track.clips[0], track.clips[2])
    }

  @Test
  fun `the last clip on the grid runs over the held tail and holds its own last slot`() =
    runTest {
      val source = MediaSource.ofPath(fixture(CLIP))
      val primary = laidTrack(TrackContent.AudioAndVideo, Duration.ZERO, source to 1.seconds)
      val bed = laidTrack(TrackContent.Audio, Duration.ZERO, source to 1_500.milliseconds)
      val plan = laidPlan(listOf(primary, bed), 1_500.milliseconds)
      val tail = plan.tailHeldBy(primary)

      val held =
        primary
          .layOnto(
            mediaTrack(AVMediaTypeVideo),
            AVMediaTypeVideo,
            AssetCache(leases),
            FrameRate.of(RATE),
            onGrid = true,
            tail = tail,
          ).single()

      held.end shouldBe outputSlotTime(tail.last + 1, FrameRate.of(RATE)).asLaid()
      held.heldFrom shouldBe outputSlotTime(tail.first - 1, FrameRate.of(RATE))
    }

  @Test
  fun `a still on the video track takes a real segment for its whole slot`() =
    runTest {
      val still = stillClip(1.seconds)
      val media = mediaTrack(AVMediaTypeVideo)

      val placement =
        ResolvedTrack(
          TrackContent.AudioAndVideo,
          looping = false,
          start = Duration.ZERO,
          clips = listOf(still),
          layer = null,
        ).layOnto(media, AVMediaTypeVideo, AssetCache(leases), FrameRate.of(RATE), onGrid = true)
          .single()

      placement.end shouldBe slotTime(1.seconds)
      CMTimeRangeGetEnd(media.timeRange).toDuration() shouldBe placement.end
    }

  @Test
  fun `spans tile the timeline from each placement to the next and the last reaches the composition's end`() {
    val source = MediaSource.ofPath(fixture(CLIP))
    val clip = laidClip(source, Duration.ZERO, 1.seconds)
    val gapped = listOf(Placement(clip, Duration.ZERO, 900.milliseconds), Placement(clip, 1.seconds, 2.seconds))

    val spans = gapped.toSpans(2_500.milliseconds, OUTPUT, OUTPUT, hdrTransfer = null)

    spans.map { it.start to it.end } shouldBe listOf(Duration.ZERO to 1.seconds, 1.seconds to 2_500.milliseconds)
  }

  @Test
  fun `a still then a video hands the overlap to the video`() =
    runTest {
      val track = overlapped(stillClip(1.seconds), videoClip(800.milliseconds, 1.seconds))
      val media = mediaTrack(AVMediaTypeVideo)

      val placements = track.layOnto(media, AVMediaTypeVideo, AssetCache(leases), FrameRate.of(RATE), onGrid = true)

      placements.map { it.start to it.end } shouldBe
        listOf(Duration.ZERO to slotTime(1.seconds), slotTime(800.milliseconds) to slotTime(1_800.milliseconds))
      val segments = media.laidSegments()
      segments.last { !it.fromClip }.end shouldBe slotTime(800.milliseconds)
      segments.first { it.fromClip }.start shouldBe slotTime(800.milliseconds)
      segments.last().end shouldBe slotTime(1_800.milliseconds)
    }

  @Test
  fun `a video then a still keeps the overlap on the video and opens the still where it ends`() =
    runTest {
      val track = overlapped(videoClip(Duration.ZERO, 1.seconds), stillClip(1.seconds, at = 800.milliseconds))
      val media = mediaTrack(AVMediaTypeVideo)

      track.layOnto(media, AVMediaTypeVideo, AssetCache(leases), FrameRate.of(RATE), onGrid = true)

      val segments = media.laidSegments()
      segments.last { it.fromClip }.end shouldBe slotTime(1.seconds)
      segments.first { !it.fromClip }.start shouldBe slotTime(1.seconds)
      segments.last().end shouldBe slotTime(1_800.milliseconds)
    }

  @Test
  fun `a still then a still hands the overlap to the later one`() =
    runTest {
      val track = overlapped(stillClip(1.seconds), stillClip(1.seconds, at = 800.milliseconds))
      val media = mediaTrack(AVMediaTypeVideo)

      val placements = track.layOnto(media, AVMediaTypeVideo, AssetCache(leases), FrameRate.of(RATE), onGrid = true)

      placements.map { it.start to it.end } shouldBe
        listOf(Duration.ZERO to slotTime(1.seconds), slotTime(800.milliseconds) to slotTime(1_800.milliseconds))
      media.laidSegments().first().start shouldBe Duration.ZERO
      media.laidSegments().last().end shouldBe slotTime(1_800.milliseconds)
      CMTimeRangeGetEnd(media.timeRange).toDuration() shouldBe slotTime(1_800.milliseconds)
    }

  @Test
  fun `a video then a video on the other lane keeps both whole on a track each`() =
    runTest {
      val track =
        overlapped(videoClip(Duration.ZERO, 1.seconds), videoClip(800.milliseconds, 1.seconds).onLane(1))
      val outgoing = mediaTrack(AVMediaTypeVideo)
      val incoming = mediaTrack(AVMediaTypeVideo)

      track.layOnto(outgoing, AVMediaTypeVideo, AssetCache(leases), FrameRate.of(RATE), onGrid = true, lane = 0)
      track.layOnto(incoming, AVMediaTypeVideo, AssetCache(leases), FrameRate.of(RATE), onGrid = true, lane = 1)

      val first = outgoing.laidSegments().filter { it.fromClip }
      first.first().start shouldBe Duration.ZERO
      first.last().end shouldBe slotTime(1.seconds)
      val second = incoming.laidSegments().filter { it.fromClip }
      second.first().start shouldBe slotTime(800.milliseconds)
      second.last().end shouldBe slotTime(1_800.milliseconds)
    }

  @Test
  fun `a silent clip's empty audio range stops where the next clip starts`() =
    runTest {
      val track = overlapped(stillClip(1.seconds), videoClip(800.milliseconds, 1.seconds))
      val media = mediaTrack(AVMediaTypeAudio)

      track.layOnto(media, AVMediaTypeAudio, AssetCache(leases), FrameRate.of(RATE), onGrid = false)

      val segments = media.laidSegments()
      segments.first().start shouldBe Duration.ZERO
      segments.first().end shouldBe 800.milliseconds
      CMTimeRangeGetEnd(media.timeRange).toDuration() shouldBe 1_800.milliseconds
    }

  @Test
  fun `spans keep their own end where two placements overlap`() {
    val clip = laidClip(MediaSource.ofPath(fixture(CLIP)), Duration.ZERO, 1.seconds)
    val overlapping =
      listOf(Placement(clip, Duration.ZERO, 1.seconds), Placement(clip, 800.milliseconds, 1_800.milliseconds))

    val spans = overlapping.toSpans(1_800.milliseconds, OUTPUT, OUTPUT, hdrTransfer = null)

    spans.map { it.start to it.end } shouldBe
      listOf(Duration.ZERO to 1.seconds, 800.milliseconds to 1_800.milliseconds)
  }

  @Test
  fun `the last span runs to its own end when that is past the composition's`() {
    val clip = laidClip(MediaSource.ofPath(fixture(CLIP)), Duration.ZERO, 1.seconds)

    val spans = listOf(Placement(clip, Duration.ZERO, 1_200.milliseconds)).toSpans(1.seconds, OUTPUT, OUTPUT, null)

    spans.single().end shouldBe 1_200.milliseconds
  }

  @Test
  fun `only the primary laid on the grid holds a tail`() {
    val source = MediaSource.ofPath(fixture(CLIP))
    val primary = laidTrack(TrackContent.AudioAndVideo, Duration.ZERO, source to 1.seconds)
    val bed = laidTrack(TrackContent.Audio, Duration.ZERO, source to 1_500.milliseconds)
    val plan = laidPlan(listOf(primary, bed), 1_500.milliseconds)

    (!plan.heldTail.isEmpty()).shouldBeTrue()
    plan.tailHeldBy(primary) shouldBe plan.heldTail
    plan.tailHeldBy(bed) shouldBe LongRange.EMPTY
    laidPlan(listOf(primary, bed), 1_500.milliseconds, path = ExportPath.Copy).tailHeldBy(primary) shouldBe
      LongRange.EMPTY
  }

  @Test
  fun `a source is opened once however many clips read it`() {
    val assets = AssetCache(leases)
    val first = MediaSource.ofPath(fixture(CLIP))
    val second = MediaSource.ofPath(fixture(OTHER_CLIP))

    assets.of(MediaSource.ofPath(fixture(CLIP))) shouldBeSameInstanceAs assets.of(first)
    assets.of(second) shouldNotBeSameInstanceAs assets.of(first)
  }

  @Test
  fun `a path a uri and bytes open as urls and a still is refused`() {
    MediaSource.ofPath("/clips/a.mp4").toNSURL(SourceLeases()).path shouldBe "/clips/a.mp4"
    MediaSource.Uri("file:///clips/b.mp4").toNSURL(SourceLeases()).absoluteString shouldBe "file:///clips/b.mp4"

    val bytes = ByteArray(1)
    val written = MediaSource.ofBytes(bytes).toNSURL(SourceLeases())
    written.fileURL shouldBe true
    written.pathExtension shouldBe containerExtensionOf(bytes)

    assertFailsWith<AvLoweringFailure> { stillClip(1.seconds).source.toNSURL(SourceLeases()) }
  }

  private class LaidSegment(
    val fromClip: Boolean,
    val start: Duration,
    val end: Duration,
  )

  private fun AVMutableCompositionTrack.laidSegments(): List<LaidSegment> =
    segments.map { raw ->
      val segment = raw as AVCompositionTrackSegment
      val target = segment.timeMapping.useContents { target.readValue() }
      LaidSegment(
        fromClip = segment.sourceURL?.lastPathComponent == CLIP,
        start = target.useContents { start.readValue() }.toDuration(),
        end = CMTimeRangeGetEnd(target).toDuration(),
      )
    }

  private fun overlapped(vararg clips: ResolvedClip): ResolvedTrack =
    ResolvedTrack(
      TrackContent.AudioAndVideo,
      looping = false,
      start = Duration.ZERO,
      clips = clips.toList(),
      layer = null,
    )

  private fun ResolvedClip.onLane(lane: Int): ResolvedClip =
    ResolvedClip(
      source = source,
      info = info,
      start = start,
      end = end,
      effects = effects,
      gain = gain,
      startsAtKeyFrame = startsAtKeyFrame,
      span = span,
      sourceIndex = sourceIndex,
      lane = lane,
    )

  private fun videoClip(
    at: Duration,
    length: Duration,
  ): ResolvedClip = laidClip(MediaSource.ofPath(fixture(CLIP)), at, length)

  private fun mediaTrack(mediaType: String?): AVMutableCompositionTrack =
    checkNotNull(AVMutableComposition().addMutableTrackWithMediaType(mediaType, kCMPersistentTrackID_Invalid))

  private fun stillClip(
    length: Duration,
    at: Duration = Duration.ZERO,
  ): ResolvedClip {
    val source = MediaSource.Image(ImageSource.ofPath("/stills/photo.png"), length)
    val info = imageMediaInfoOf(Size(640, 360), EXIF_ORIENTATION_NORMAL, "png", length)
    return ResolvedClip(
      source = source,
      info = info,
      start = Duration.ZERO,
      end = length,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, length),
      startsAtKeyFrame = false,
      span = TimeRange.of(at, at + length),
      sourceIndex = 0,
      lane = 0,
    )
  }

  private fun slotTime(time: Duration): Duration =
    outputSlotTime(outputSlotOf(time, FrameRate.of(RATE)), FrameRate.of(RATE)).asLaid()

  private fun Duration.asLaid(): Duration = toCMTime().toDuration()

  private companion object {
    const val CLIP = "apple_export_a.mp4"
    const val OTHER_CLIP = "apple_export_b.mp4"
    const val RATE = 30
    val OUTPUT = Size(320, 180)

    val OFF_GRID = 210.milliseconds
  }
}
