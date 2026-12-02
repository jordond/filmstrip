package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import android.util.SparseArray
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputLengthOf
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
import dev.jordond.filmstrip.media3.internal.bounds.ClipWindow
import dev.jordond.filmstrip.media3.internal.bounds.FrameBounds
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the media3 frame grid suites share: the tracks they lower, and the readers that turn a lowered
 * sequence into the items and times it holds.
 */
abstract class Media3FrameGridCase {
  @BeforeTest
  fun stubAndroid() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
    // The mixer a run of clips takes keeps its matrices in a SparseArray, which the host's stubs throw from.
    mockkConstructor(SparseArray::class)
    every { anyConstructed<SparseArray<Any>>().put(any(), any()) } just runs
  }

  @AfterTest
  fun releaseAndroid() {
    unmockkAll()
  }

  internal fun ResolvedComposition.lower(vararg read: Pair<ResolvedClip, FrameBounds>): List<EditedMediaItemSequence> =
    toMedia3(boundsOf(this, *read)).sequences

  /**
   * What the driver would read for every clip of [composition] off a 30 fps source, with [read] in place of that for
   * the clips it names.
   */
  internal fun boundsOf(
    composition: ResolvedComposition,
    vararg read: Pair<ResolvedClip, FrameBounds>,
  ): Media3ClipReads {
    val named = read.toMap()
    return Media3ClipReads(
      composition.tracks.flatMap { it.clips }.associate { clip ->
        ClipWindow(clip.source, clip.start, clip.end) to
          (named[clip] ?: readAround(clip.start, clip.end))
      },
    )
  }

  // What the walk reads off a source of SOURCE_LENGTH, from the sample before [start] to two past [end].
  internal fun samplesAround(
    start: Duration,
    end: Duration,
  ): List<Duration> {
    val last = SOURCE_LENGTH.inWholeMicroseconds * SOURCE_RATE / MICROS_PER_SECOND - 1
    val from = (start.inWholeMicroseconds * SOURCE_RATE / MICROS_PER_SECOND - 1).coerceAtLeast(0)
    val to = (end.inWholeMicroseconds * SOURCE_RATE / MICROS_PER_SECOND + 2).coerceAtMost(last)
    return (from..to).map(::sample)
  }

  // What the walk reads around [start] and [end], stopping on the sample after the last or at the end of SOURCE_LENGTH.
  internal fun readAround(
    start: Duration,
    end: Duration,
  ): FrameBounds {
    val samples = samplesAround(start, end)
    return FrameBounds(samples, sampleAtOrAfter(samples.last() + 1.microseconds).coerceAtMost(SOURCE_LENGTH))
  }

  // A source whose container ends at [end], which is every sample before it.
  internal fun sourceEndingAt(end: Duration): FrameBounds =
    FrameBounds((0L..end.inWholeMicroseconds * SOURCE_RATE / MICROS_PER_SECOND).map(::sample).filter { it < end }, end)

  // The sample the shared rule picks for [slot] of [clip].
  internal fun shownAt(
    clip: ResolvedClip,
    slot: Long,
    frameRate: FrameRate,
  ): Duration {
    val samples = samplesAround(clip.start, clip.end)
    val time = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, frameRate, clip.runStart)
    return samples[checkNotNull(nearestSourceFrame(samples, time))]
  }

  // The source's samples sit on its own 30 fps ladder, each at k * 1/30 s in whole microseconds.
  internal fun sample(index: Long): Duration = (index * MICROS_PER_SECOND / SOURCE_RATE).microseconds

  internal fun sampleAtOrAfter(time: Duration): Duration {
    var index = time.inWholeMicroseconds * SOURCE_RATE / MICROS_PER_SECOND
    while (sample(index) < time) index++
    return sample(index)
  }

  internal fun sampleBefore(time: Duration): Duration {
    var index = time.inWholeMicroseconds * SOURCE_RATE / MICROS_PER_SECOND
    while (sample(index) >= time) index--
    return sample(index)
  }

  internal fun EditedMediaItem.clippedUs(): Long =
    mediaItem.clippingConfiguration.endPositionUs - mediaItem.clippingConfiguration.startPositionUs

  internal fun EditedMediaItem.window(): Pair<Long, Long> =
    mediaItem.clippingConfiguration.startPositionUs to mediaItem.clippingConfiguration.endPositionUs

  internal fun slotLengthUs(
    clip: ResolvedClip,
    frameRate: FrameRate,
  ): Long {
    val slots = outputSlotsOf(clip.span, frameRate)
    return (outputSlotTime(slots.last + 1, frameRate) - outputSlotTime(slots.first, frameRate)).inWholeMicroseconds
  }

  internal fun composition(
    clips: List<ResolvedClip>,
    frameRate: FrameRate,
    trackStart: Duration = Duration.ZERO,
    content: TrackContent = TrackContent.AudioAndVideo,
    path: ExportPath = ExportPath.Transcode,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks = listOf(ResolvedTrack(content = content, looping = false, start = trackStart, clips = clips)),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = FRAME,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = frameRate,
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = FRAME,
      fill = Fill.Black,
      duration = trackStart + clips.fold(Duration.ZERO) { total, clip -> total + clip.sourceDuration },
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = path,
    )

  internal fun clip(
    source: String,
    length: Duration,
    at: Duration,
    start: Duration = TRIM_START,
    speed: Double = 1.0,
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.of(source),
      info =
        MediaInfo(
          duration = SOURCE_LENGTH,
          video =
            VideoTrackInfo(
              codedSize = FRAME,
              displaySize = FRAME,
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
      end = start + length,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, outputLengthOf(length, speed)),
      startsAtKeyFrame = false,
      span = TimeRange.of(at, at + outputLengthOf(length, speed)),
      sourceIndex = 0,
      speed = speed,
    )

  internal companion object {
    val SPEEDS = listOf(CLIP_SPEED_RANGE.start, 0.7, 1.5, CLIP_SPEED_RANGE.endInclusive)
    val FRAME = Size(320, 180)
    val SOURCE_LENGTH = 4.seconds

    // Off a whole millisecond, so a window clipped in milliseconds reads differently from one in microseconds.
    val TRIM_START = 250.milliseconds + 250.microseconds

    const val SOURCE_RATE = 30L
    const val MICROS_PER_SECOND = 1_000_000L
  }
}
