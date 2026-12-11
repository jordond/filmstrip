package dev.jordond.filmstrip.media3

import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.platformProber
import dev.jordond.filmstrip.internal.undecodableSource
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FormatHint
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.NEUTRAL_CONTAINER_EXTENSION
import dev.jordond.filmstrip.media.PixelAspect
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.containerExtensionOf
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.displaySizeOf
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.test.HevcAlphaClips
import dev.jordond.filmstrip.test.NtscClip
import dev.jordond.filmstrip.test.ThreeAudio
import dev.jordond.filmstrip.test.ThreeAudioGapped
import dev.jordond.filmstrip.test.ThreeAudioMatroska
import dev.jordond.filmstrip.test.ThreeAudioTs
import dev.jordond.filmstrip.test.UnreadableCase
import dev.jordond.filmstrip.test.WebmAlphaClips
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.test.Test

class AndroidProbeTest {
  private val probe = Media3ExportProbe()

  @Test
  fun readsTheTrackRatherThanTheContainer() =
    runTest(timeout = TIMEOUT) {
      val info = infoOf(CLIP)
      val video = withClue("no video track") { info.video.shouldNotBeNull() }

      withClue("video codec: ${video.codec}") { video.codec.kind shouldBe CodecKind.H264 }
      withClue("audio codec") {
        info.audio
          .shouldNotBeNull()
          .codec.kind shouldBe CodecKind.Aac
      }
    }

  @Test
  fun readsTheFrameRateTheClipWasEncodedAt() =
    runTest(timeout = TIMEOUT) {
      val thirty = infoOf(CLIP)
      val twentyFour = infoOf(CLIP_24FPS)
      val ntsc = infoOf(NtscClip.FILE_NAME)

      withClue("30fps clip") { thirty.video?.frameRate shouldBe FrameRate.of(30) }
      withClue("24fps clip") { twentyFour.video?.frameRate shouldBe FrameRate.of(24) }
      withClue("29.97fps clip") { ntsc.video?.frameRate shouldBe NtscClip.RATE }
    }

  @Test
  fun readsThePixelAspectTheMovieStatesAndGrowsTheDisplaySizeByIt() =
    runTest(timeout = TIMEOUT) {
      val video = withClue("no video track") { infoOf(ANAMORPHIC_CLIP).video.shouldNotBeNull() }
      val ratio = PixelAspect(4, 3).ratio

      withClue("pixel aspect of ${video.pixelAspectRatio}") { video.pixelAspectRatio shouldBe ratio }
      withClue("display size ${video.displaySize}") {
        video.displaySize shouldBe displaySizeOf(video.codedSize, 0, ratio)
      }
      withClue("coded size ${video.codedSize}") { video.codedSize shouldBe Size(480, 360) }
    }

  @Test
  fun readsTheChannelsAndSampleRateOffTheAudioTrack() =
    runTest(timeout = TIMEOUT) {
      val audio = withClue("no audio track") { infoOf(CLIP).audio.shouldNotBeNull() }

      withClue("the fixture is stereo") { audio.channelCount shouldBe 2 }
      withClue("the fixture is 48kHz") { audio.sampleRate shouldBe 48_000 }
    }

  @Test
  fun readsTenBitBt2020OffAnHdrClip() =
    runTest(timeout = TIMEOUT) {
      val video = withClue("no video track") { infoOf(HDR_CLIP).video.shouldNotBeNull() }

      video.codec.kind shouldBe CodecKind.Hevc
      withClue("the fixture is ten bit") { video.bitDepth shouldBe 10 }
      video.colorSpace shouldBe ColorSpace.Bt2020
      video.hdrTransfer shouldBe HdrTransfer.Pq
    }

  @Test
  fun readsEightBitOffAnSdrClip() =
    runTest(timeout = TIMEOUT) {
      val video = withClue("no video track") { infoOf(CLIP).video.shouldNotBeNull() }

      withClue("H.264 High is eight bit") { video.bitDepth shouldBe 8 }
    }

  @Test
  fun readsABufferTheSameWayItReadsTheFileItCameFrom() =
    runTest(timeout = TIMEOUT) {
      val bytes = bytesOf(CLIP)
      val fromFile = infoOf(CLIP)

      val fromBytes = probe.infoOf(MediaSource.ofBytes(bytes, FormatHint.Mp4))

      withClue("duration") { fromBytes.duration shouldBe fromFile.duration }
      withClue("video codec") { fromBytes.video?.codec?.kind shouldBe fromFile.video?.codec?.kind }
      withClue("frame") { fromBytes.video?.displaySize shouldBe fromFile.video?.displaySize }
      withClue("frame rate") { fromBytes.video?.frameRate shouldBe fromFile.video?.frameRate }
      withClue("audio codec") { fromBytes.audio?.codec?.kind shouldBe fromFile.audio?.codec?.kind }
      withClue("sample rate") { fromBytes.audio?.sampleRate shouldBe fromFile.audio?.sampleRate }
    }

  @Test
  fun readsAnUnhintedBufferBySniffingIt() =
    runTest(timeout = TIMEOUT) {
      val bytes = bytesOf(CLIP)

      val info = probe.infoOf(MediaSource.ofBytes(bytes))

      withClue("no video track") { info.video.shouldNotBeNull() }.codec.kind shouldBe CodecKind.H264
    }

  @Test
  fun readsABufferUnderTheNeutralName() =
    runTest(timeout = TIMEOUT) {
      val bytes = silentAmr()

      containerExtensionOf(bytes) shouldBe NEUTRAL_CONTAINER_EXTENSION
      val audio = probe.infoOf(MediaSource.ofBytes(bytes)).audio

      withClue("no audio track") { audio.shouldNotBeNull() }.sampleRate shouldBe AMR_SAMPLE_RATE
    }

  @Test
  fun namesTheTracksOfAGappedFixtureByTheirTrackHeaders() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(ThreeAudioGapped.fileName)

      withClue("core's platform prober") {
        ThreeAudioGapped.assertProbed(platformProber().probe(source).shouldBeInstanceOf<ProbeResult.Success>().info)
      }
      withClue("the media3 prober") { ThreeAudioGapped.assertProbed(probe.infoOf(source)) }
    }

  @Test
  fun listsEveryAudioTrackWithItsIdLanguageAndDefaultFlag() =
    runTest(timeout = TIMEOUT) {
      ThreeAudio.assertProbed(infoOf(ThreeAudio.FILE_NAME))
    }

  @Test
  fun readsAMatroskaFilesTracksByTheirPlaceAndItsOwnDefaultFlag() =
    runTest(timeout = TIMEOUT) {
      ThreeAudioMatroska.assertProbed(infoOf(ThreeAudioMatroska.fileName))
    }

  @Test
  fun readsATransportStreamsTracksByTheirPlace() =
    runTest(timeout = TIMEOUT) {
      ThreeAudioTs.assertProbed(infoOf(ThreeAudioTs.fileName))
    }

  @Test
  fun readsTheTrackHeadersOfAnMp4PackedInsideALargerFile() =
    runTest(timeout = TIMEOUT) {
      probe.fixtureFile(ThreeAudio.FILE_NAME)
      val packed = MediaSource.ofUri(PackedFixtureProvider.uriOf(ThreeAudio.FILE_NAME))

      withClue("core's platform prober") {
        ThreeAudio.assertProbed(platformProber().probe(packed).shouldBeInstanceOf<ProbeResult.Success>().info)
      }
      withClue("the media3 prober") { ThreeAudio.assertProbed(probe.infoOf(packed)) }
    }

  private fun bytesOf(name: String): ByteArray = probe.fixtureFile(name).readBytes()

  @Test
  fun readsAVp9WebmWithAlphaAsAlpha() =
    runTest(timeout = TIMEOUT) {
      val file =
        File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "alpha-tagged.webm").apply {
          writeBytes(Base64.decode(WebmAlphaClips.TAGGED))
        }
      val info = probe.infoOf(MediaSource.ofPath(file.path))

      withClue("the fixture is a VP9 track") {
        info.video
          .shouldNotBeNull()
          .codec.kind shouldBe CodecKind.Vp9
      }
      withClue("the platform decodes its alpha") { info.video?.hasAlpha shouldBe true }
    }

  @Test
  fun readsAnHevcClipWithAnAlphaLayer() =
    runTest(timeout = TIMEOUT) {
      for ((name, clip) in listOf("half" to HevcAlphaClips.HALF, "ramp" to HevcAlphaClips.RAMP)) {
        val info = probe.infoOf(layered(name, Base64.decode(clip)))

        withClue("the $name clip's codec") {
          info.video
            .shouldNotBeNull()
            .codec.kind shouldBe CodecKind.Hevc
        }
        withClue("the $name clip's alpha") { info.video?.hasAlpha shouldBe true }
      }
      withClue("an HEVC clip of one layer") { infoOf(HDR_CLIP).video?.hasAlpha shouldBe false }
    }

  @Test
  fun refusesAnHevcClipWithAnAlphaLayerThatDoesNotDecode() =
    runTest(timeout = TIMEOUT) {
      val garbled = UnreadableCase.GarbledMdat.bytesFrom(Base64.decode(HevcAlphaClips.RAMP)).shouldNotBeNull()
      val source = layered("garbled", garbled)

      val failure = platformProber().probe(source).shouldBeInstanceOf<ProbeResult.Failure>()
      failure.error.message shouldBe undecodableSource(source.describe()).message
    }

  private fun layered(
    name: String,
    bytes: ByteArray,
  ): MediaSource {
    val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    return MediaSource.ofPath(File(cache, "layered-$name.mov").apply { writeBytes(bytes) }.path)
  }

  private suspend fun infoOf(name: String): MediaInfo = probe.infoOf(probe.fixture(name))

  private companion object {
    const val CLIP_24FPS = "android_export_24fps.mp4"
    const val ANAMORPHIC_CLIP = "android_export_anamorphic.mp4"
  }
}

internal fun silentAmr(): ByteArray {
  val frame = ByteArray(AMR_FRAME_BYTES).also { it[0] = AMR_12K2_FRAME_HEADER }
  return "#!AMR\n".encodeToByteArray() + ByteArray(AMR_FRAME_BYTES * AMR_FRAMES_PER_SECOND) { frame[it % frame.size] }
}

private const val AMR_SAMPLE_RATE = 8_000
private const val AMR_FRAME_BYTES = 32
private const val AMR_FRAMES_PER_SECOND = 50
private const val AMR_12K2_FRAME_HEADER: Byte = 0x3C
