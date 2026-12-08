package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.transformer.Composition
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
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

@OptIn(InternalFilmstripApi::class)
class Media3OutputRateTest {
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
  fun `a source below the planned rate is resampled to it across the middle of the range`() {
    listOf(8_000, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100).forEach { source ->
      val processor = lowered(sourceRate = source, plannedRate = PLANNED).effects.audioProcessors.single()

      processor.shouldBeInstanceOf<SonicAudioProcessor>()
      processor.configure(AudioProcessor.AudioFormat(source, 2, 2)).sampleRate shouldBe PLANNED
    }
  }

  @Test
  fun `a source already at the planned rate adds no processor`() {
    lowered(sourceRate = PLANNED, plannedRate = PLANNED).effects.audioProcessors.shouldBeEmpty()
  }

  @Test
  fun `a plan with no audio format adds no processor`() {
    lowered(sourceRate = 24_000, plannedRate = null).effects.audioProcessors.shouldBeEmpty()
  }

  private fun lowered(
    sourceRate: Int,
    plannedRate: Int?,
  ) = composition(sourceRate, plannedRate).toMedia3OnDeviceRoute(NO_READS)

  private fun composition(
    sourceRate: Int,
    plannedRate: Int?,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks =
        listOf(
          ResolvedTrack(
            content = TrackContent.Audio,
            looping = false,
            start = Duration.ZERO,
            clips = listOf(clip(sourceRate)),
            layer = null,
          ),
        ),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = Size(640, 360),
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Opus,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = plannedRate?.let { AudioFormat(it, 2) },
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = Size(640, 360),
      fill = Fill.Black,
      duration = CLIP_LENGTH,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = null,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = ExportPath.Transcode,
    )

  private fun clip(sourceRate: Int): ResolvedClip =
    ResolvedClip(
      source = MediaSource.ofPath("clip.m4a"),
      info =
        MediaInfo(
          duration = 2.seconds,
          video = null,
          audioTracks =
            listOf(
              AudioTrackInfo(
                id = AudioTrackId(1),
                codec = trackCodecOf("mp4a"),
                sampleRate = sourceRate,
                channelCount = 2,
                bitrate = null,
                language = null,
                isDefault = true,
              ),
            ),
          isExportable = true,
        ),
      start = TRIM_START,
      end = TRIM_START + CLIP_LENGTH,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, CLIP_LENGTH),
      startsAtKeyFrame = false,
      span = TimeRange.of(Duration.ZERO, CLIP_LENGTH),
      sourceIndex = 0,
      lane = 0,
    )

  private companion object {
    val TRIM_START = 210.milliseconds
    val CLIP_LENGTH = 500.milliseconds
    const val PLANNED = 48_000
    val NO_READS = Media3ClipReads(emptyMap(), emptyMap(), emptyMap())
  }
}
