package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import android.util.SparseArray
import androidx.media3.common.C
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class Media3CrossfadeSequencesTest {
  @BeforeTest
  fun stubAndroid() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
    mockkConstructor(SparseArray::class)
    every { anyConstructed<SparseArray<Any>>().put(any(), any()) } just runs
  }

  @AfterTest
  fun releaseAndroid() {
    unmockkAll()
  }

  @Test
  fun `two overlapping clips land on different audio sequences`() {
    val first = sounding("a.mp4", at = Duration.ZERO, length = 1.seconds, lane = 0)
    val second = sounding("b.mp4", at = 800.milliseconds, length = 1.seconds, lane = 1)

    val sequences = lowered(first, second)

    sequences.size shouldBe 2
    sequences.map { it.trackTypes } shouldBe List(2) { setOf(C.TRACK_TYPE_AUDIO) }
    sequences.map { it.editedMediaItems.count { item -> !item.isHole() } } shouldBe listOf(1, 1)
  }

  @Test
  fun `each item sits at its span with the gaps of its own lane`() {
    val clips =
      listOf(
        sounding("a.mp4", at = Duration.ZERO, length = 1.seconds, lane = 0),
        sounding("b.mp4", at = 800.milliseconds, length = 1.seconds, lane = 1),
        sounding("c.mp4", at = 1_600.milliseconds, length = 1.seconds, lane = 0),
        sounding("d.mp4", at = 2_400.milliseconds, length = 1.seconds, lane = 1),
      )

    val sequences = lowered(*clips.toTypedArray())

    sequences.map { it.placed() } shouldBe
      listOf(
        listOf(Duration.ZERO, 1_600.milliseconds),
        listOf(800.milliseconds, 2_400.milliseconds),
      )
    sequences.map { it.placedLengths() } shouldBe List(2) { listOf(1.seconds, 1.seconds) }
  }

  @Test
  fun `a track with no overlap still lowers to one sequence with no gap`() {
    val clips = List(3) { sounding("c$it.mp4", at = it.seconds, length = 1.seconds, lane = 0) }

    val sequences = lowered(*clips.toTypedArray())

    sequences.size shouldBe 1
    sequences.single().editedMediaItems.size shouldBe 3
    sequences.single().editedMediaItems.none { it.isHole() } shouldBe true
  }

  @Test
  fun `a track starting late leads its one sequence with a gap of its start`() {
    val clips = List(2) { sounding("c$it.mp4", at = 700.milliseconds + it.seconds, length = 1.seconds, lane = 0) }

    val sequence = lowered(*clips.toTypedArray(), start = 700.milliseconds).single()

    sequence.editedMediaItems.first().isHole() shouldBe true
    sequence.editedMediaItems.first().durationUs shouldBe 700.milliseconds.inWholeMicroseconds
    sequence.placed() shouldBe listOf(700.milliseconds, 1_700.milliseconds)
  }

  @Test
  fun `a still between two sounding clips lowers to an item then a gap then an item`() {
    val before = sounding("a.mp4", at = Duration.ZERO, length = 1.seconds, lane = 0)
    val still = still(at = 1.seconds, length = 500.milliseconds)
    val after = sounding("b.mp4", at = 1_500.milliseconds, length = 1.seconds, lane = 0)

    val items = lowered(before, still, after).single().editedMediaItems

    items.map { it.isHole() } shouldBe listOf(false, true, false)
    items[1].durationUs shouldBe 500.milliseconds.inWholeMicroseconds
  }

  @Test
  fun `back to back clips at a speed other than one lay no gap`() {
    listOf(List(CLIPS_IN_A_ROW) { SLOWED }, MIXED_SPEEDS).forEach { speeds ->
      var at = Duration.ZERO
      val clips =
        speeds.mapIndexed { index, speed ->
          sped("c$index.mp4", at, speed).also { at = checkNotNull(it.span.endExclusive) }
        }

      val items = lowered(*clips.toTypedArray()).single().editedMediaItems

      withClue("speeds $speeds") {
        items.size shouldBe clips.size
        items.none { it.isHole() } shouldBe true
      }
    }
  }

  private fun lowered(
    vararg clips: ResolvedClip,
    start: Duration = Duration.ZERO,
  ): List<EditedMediaItemSequence> =
    composition(clips.toList(), start).toMedia3OnDeviceRoute(Media3ClipReads.None).sequences

  private fun EditedMediaItem.isHole(): Boolean = mediaItem.localConfiguration == null

  private fun EditedMediaItemSequence.placed(): List<Duration> {
    var at = 0L
    val starts = mutableListOf<Duration>()
    editedMediaItems.forEach { item ->
      if (item.isHole()) {
        at += item.durationUs
      } else {
        starts += at.microseconds
        at += item.laidUs()
      }
    }
    return starts
  }

  private fun EditedMediaItemSequence.placedLengths(): List<Duration> =
    editedMediaItems.filterNot { it.isHole() }.map { it.laidUs().microseconds }

  private fun EditedMediaItem.laidUs(): Long =
    mediaItem.clippingConfiguration.endPositionUs - mediaItem.clippingConfiguration.startPositionUs

  private fun composition(
    clips: List<ResolvedClip>,
    start: Duration,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(content = TrackContent.Audio, looping = false, start = start, clips = clips, layer = null),
        ),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = FRAME,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = FRAME,
      fill = Fill.Black,
      duration = clips.maxOf { checkNotNull(it.span.endExclusive) },
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = ExportPath.Transcode,
    )

  private fun sounding(
    source: String,
    at: Duration,
    length: Duration,
    lane: Int,
  ): ResolvedClip = laid(MediaSource.ofPath(source), at, length, lane, audible = true)

  private fun sped(
    source: String,
    at: Duration,
    speed: Double,
  ): ResolvedClip {
    val steps = steadySpeedSteps(speed, SPED_SOURCE)
    return laid(MediaSource.ofPath(source), at, steps.outputLength, 0, audible = true, speed = steps)
  }

  private fun still(
    at: Duration,
    length: Duration,
  ): ResolvedClip = laid(MediaSource.Image(ImageSource.ofPath("still.png"), length), at, length, 0, audible = false)

  private fun laid(
    source: MediaSource,
    at: Duration,
    length: Duration,
    lane: Int,
    audible: Boolean,
    speed: SpeedSteps? = null,
  ): ResolvedClip =
    ResolvedClip(
      source = source,
      info =
        MediaInfo(
          duration = SOURCE_LENGTH,
          video = null,
          audioTracks =
            if (audible) {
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
              )
            } else {
              emptyList()
            },
          isExportable = true,
        ),
      start = Duration.ZERO,
      end = if (speed == null) length else SPED_SOURCE,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, length),
      startsAtKeyFrame = false,
      span = TimeRange.of(at, at + length),
      sourceIndex = 0,
      lane = lane,
      speed = speed ?: steadySpeedSteps(1.0, length),
    )

  private companion object {
    val FRAME = Size(320, 180)
    val SOURCE_LENGTH = 4.seconds
    const val SLOWED = 0.7
    val SPED_SOURCE = 1.seconds
    const val CLIPS_IN_A_ROW = 6
    val MIXED_SPEEDS = listOf(0.7, 1.3, 0.45, 2.0, 0.7, 0.9)
  }
}
