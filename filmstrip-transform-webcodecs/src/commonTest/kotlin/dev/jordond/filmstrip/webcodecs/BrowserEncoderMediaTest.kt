package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.encode.resolveAudioBitrate
import dev.jordond.filmstrip.webcodecs.internal.BrowserEncoder
import dev.jordond.filmstrip.webcodecs.internal.EncodedFile
import dev.jordond.filmstrip.webcodecs.internal.interop.ArrayBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.OfflineAudioContext
import dev.jordond.filmstrip.webcodecs.internal.interop.muxCodecKey
import dev.jordond.filmstrip.webcodecs.internal.interop.toFloat32Array
import dev.jordond.filmstrip.webcodecs.internal.verify
import dev.jordond.filmstrip.webcodecs.internal.verifyAudio
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFailsWith

class BrowserEncoderMediaTest {
  @Test
  fun everyFrameAddedReadsBackFromTheFinishedFile() =
    runTest {
      val render = renderOf(videoComposition())
      val encoder = BrowserEncoder.open(render)
      encoder.addFrames()

      val file = encoder.finish()
      val verified = withClue("the finished file did not read back") { file.verify().shouldNotBeNull() }

      withClue("the finished file was empty") { (file.byteLength > 0) shouldBe true }
      verified.decodedFrames shouldBe FRAMES.toLong()
      verified.video?.codec shouldBe muxCodecKey(VideoCodec.H264)
      val expectedUs = FRAMES * render.stepUs
      withClue("the file ran ${verified.durationUs}us") {
        (abs(verified.durationUs - expectedUs) < render.stepUs) shouldBe true
      }
    }

  @Test
  fun aVp9RenderWritesAFileThatReadsBackAsVp9() =
    runTest {
      val render = renderOf(videoComposition(), ExportSpec(videoCodec = VideoCodec.Vp9, audioCodec = AudioCodec.None))
      val encoder = BrowserEncoder.open(render)
      encoder.addFrames()

      val verified = withClue("the finished file did not read back") { encoder.finish().verify().shouldNotBeNull() }

      verified.video?.codec shouldBe muxCodecKey(VideoCodec.Vp9)
      verified.decodedFrames shouldBe FRAMES.toLong()
    }

  @Test
  fun aVp8RenderWritesWebmThatReadsBackAsVp8() = assertCodecRoundTrip(VideoCodec.Vp8, Container.WebM)

  @Test
  fun anAv1RenderWritesMp4ThatReadsBackAsAv1() = assertCodecRoundTrip(VideoCodec.Av1, Container.Mp4)

  @Test
  fun aMixHandedToARenderWithNoAudioIsDropped() =
    runTest {
      val render = renderOf(videoComposition())
      render.audioFormat.shouldBeNull()
      val encoder = BrowserEncoder.open(render)
      encoder.addFrames()

      val mix = OfflineAudioContext(2, MIX_FRAMES, SAMPLE_RATE).createBuffer(2, MIX_FRAMES, SAMPLE_RATE)
      encoder.addAudio(mix)
      val verified = encoder.finish().verify().shouldNotBeNull()

      withClue("a render with no audio wrote an audio track") { verified.audio.shouldBeNull() }
    }

  @Test
  fun anAudioOnlyEncoderRefusesAFrame() =
    runTest {
      val composition = videoComposition(audio = AudioSpec.AudioOnly, bytes = makeClipWithAudio(frames = 30))
      val render = renderOf(composition, autoAudioSpec())
      withClue("this browser encodes no audio, so the plan drops it") { render.audioCodec shouldNotBe AudioCodec.None }
      val encoder = BrowserEncoder.open(render)
      val frame = greyFrame(0)

      try {
        val refused = assertFailsWith<IllegalStateException> { encoder.add(frame) }
        refused.message shouldBe "This output writes no video track, so it takes no frames."
      } finally {
        frame.close()
        encoder.cancel()
      }
    }

  @Test
  fun anAudioOnlyFileLandsNearThePlannedAudioBitrate() =
    runTest {
      for (asked in listOf(Bitrate.kbps(96), Bitrate.kbps(256))) {
        val composition = videoComposition(audio = AudioSpec.AudioOnly, bytes = makeClipWithAudio(frames = 30))
        val spec = ExportSpec(audioBitrate = asked)
        val render = renderOf(composition, spec)
        val format = render.audioFormat.shouldNotBeNull()
        val planned = resolveAudioBitrate(spec, render.audioCodec, format, null).shouldNotBeNull().bitsPerSecond
        render.audioBitrate shouldBe planned.toInt()
        val encoder = BrowserEncoder.open(render)
        encoder.addAudio(noise(format.sampleRate, format.channelCount))

        val file = encoder.finish()
        val verified = withClue("the finished file did not read back") { file.verifyAudio().shouldNotBeNull() }
        val measured = file.byteLength * BITS_PER_BYTE / (verified.durationUs / MICROS_PER_SECOND)

        withClue("${render.audioCodec} measured $measured bps against a planned $planned") {
          measured shouldBe (planned.toDouble() plusOrMinus planned * TOLERANCE)
        }
      }
    }

  @Test
  fun cancellingBeforeAnyFrameIsSafeTwice() =
    runTest {
      val encoder = BrowserEncoder.open(renderOf(videoComposition()))

      encoder.cancel()
      encoder.cancel()
    }

  @Test
  fun aBufferTheDemuxerRefusesFailsVerification() =
    runTest {
      val junk = EncodedFile(ArrayBuffer(JUNK_BYTES), "video/mp4")

      junk.byteLength shouldBe JUNK_BYTES
      junk.verify().shouldBeNull()
      junk.verifyAudio().shouldBeNull()
    }

  private fun assertCodecRoundTrip(
    codec: VideoCodec,
    container: Container,
  ) = runTest {
    val render = renderOf(videoComposition(), ExportSpec(videoCodec = codec, audioCodec = AudioCodec.None))
    if (render.videoEncoding?.muxCodec != muxCodecKey(codec)) return@runTest
    render.container shouldBe container
    val encoder = BrowserEncoder.open(render)
    encoder.addFrames()

    val verified = withClue("the finished file did not read back") { encoder.finish().verify().shouldNotBeNull() }

    verified.video?.codec shouldBe muxCodecKey(codec)
    verified.decodedFrames shouldBe FRAMES.toLong()
  }

  private suspend fun BrowserEncoder.addFrames() {
    repeat(FRAMES) { index ->
      val frame = greyFrame(index)
      try {
        add(frame)
      } finally {
        frame.close()
      }
    }
  }

  private fun noise(
    sampleRate: Int,
    channels: Int,
  ): AudioBuffer {
    val frames = sampleRate * NOISE_SECONDS
    val buffer =
      OfflineAudioContext(
        channels,
        frames,
        sampleRate.toFloat(),
      ).createBuffer(channels, frames, sampleRate.toFloat())
    val random = Random(NOISE_SEED)
    repeat(channels) { channel ->
      buffer.copyToChannel(FloatArray(frames) { random.nextFloat() - 0.5f }.toFloat32Array(), channel, 0)
    }
    return buffer
  }

  private suspend fun videoComposition(
    audio: AudioSpec = AudioSpec.Remove,
    bytes: ByteArray? = null,
  ): Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes ?: makeClip(frames = FRAMES)))))),
      audio = audio,
    )

  private companion object {
    const val FRAMES = 6
    const val SAMPLE_RATE = 48_000f
    const val MIX_FRAMES = 4_800
    const val NOISE_SECONDS = 4
    const val NOISE_SEED = 7
    const val BITS_PER_BYTE = 8.0
    const val MICROS_PER_SECOND = 1_000_000.0

    const val TOLERANCE = 0.15
    const val JUNK_BYTES = 64
  }
}
