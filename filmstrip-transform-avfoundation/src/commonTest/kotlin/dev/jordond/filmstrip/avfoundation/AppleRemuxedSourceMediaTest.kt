package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.RemuxFixtures
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.test.ThreeAudio
import dev.jordond.filmstrip.test.ThreeAudioMatroska
import dev.jordond.filmstrip.test.ThreeAudioTs
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import kotlin.experimental.ExperimentalNativeApi
import kotlin.math.abs
import kotlin.native.OsFamily
import kotlin.native.Platform
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
class AppleRemuxedSourceMediaTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }
  private val leases = SourceLeases()

  @AfterTest
  fun giveBackClaims() {
    leases.close()
  }

  @Test
  fun `a matroska file reads as the mp4 of the same streams`() =
    runTest(timeout = TIMEOUT) {
      val matroska = probe(ThreeAudioMatroska.fileName)
      val mp4 = probe(ThreeAudio.FILE_NAME)

      val video = matroska.video.shouldNotBeNull()
      val expected = mp4.video.shouldNotBeNull()
      video.codedSize shouldBe expected.codedSize
      video.displaySize shouldBe expected.displaySize
      video.rotationDegrees shouldBe expected.rotationDegrees
      video.frameRate shouldBe expected.frameRate
      video.codec shouldBe expected.codec
      abs((matroska.duration - mp4.duration).inWholeMilliseconds).toInt() shouldBeInRange 0..DURATION_SLACK_MS
      matroska.audioTracks.map { Triple(it.codec, it.channelCount, it.sampleRate) } shouldBe
        mp4.audioTracks.map { Triple(it.codec, it.channelCount, it.sampleRate) }
      matroska.audioTracks.map { it.language } shouldBe mp4.audioTracks.map { it.language }
      ThreeAudioMatroska.assertProbed(matroska)
    }

  @Test
  fun `a second probe of a path reuses the derived file`() =
    runTest(timeout = TIMEOUT) {
      val source = MediaSource.ofPath(fixture(ThreeAudioMatroska.fileName))

      val first = AppleScratch.openableUrl(source, leases).shouldNotBeNull().path
      val second = AppleScratch.openableUrl(source, leases).shouldNotBeNull().path

      second shouldBe first
      first.shouldNotBeNull().endsWith(".mp4") shouldBe true
    }

  @Test
  fun `a clip on the second track of a matroska file plays that track`() =
    runTest(timeout = TIMEOUT) {
      val track = ThreeAudioMatroska.tracks[1]
      val heard = exported(MediaSource.ofPath(fixture(ThreeAudioMatroska.fileName)), track.id, "matroska")

      assertHears(heard, track.toneHz, ThreeAudioMatroska.tracks.map { it.toneHz })
    }

  @Test
  fun `the middle frame of a matroska file is the frame of its mp4`() =
    runTest(timeout = TIMEOUT) {
      val remuxed =
        AppleScratch
          .openableUrl(
            MediaSource.ofPath(fixture(ThreeAudioMatroska.fileName)),
            leases,
          ).shouldNotBeNull()

      val read = frameOf(remuxed.path.shouldNotBeNull(), MIDDLE)
      val expected = frameOf(fixture(ThreeAudio.FILE_NAME), MIDDLE)

      listOf(0.2f to 0.2f, 0.5f to 0.5f, 0.8f to 0.8f).forEach { (x, y) ->
        withClue("at $x $y") { read.average(x, y) shouldBe expected.average(x, y) }
      }
    }

  @Test
  fun `a codec of each kind is read and exported`() =
    runTest(timeout = TIMEOUT) {
      listOf(RemuxFixtures.HevcOpusMatroska, RemuxFixtures.H264FlacMatroska, RemuxFixtures.NtscBframesTs)
        .forEach { clip ->
          withClue(clip.fileName) {
            val info = probe(clip.fileName)
            info.video.shouldNotBeNull()
            info.audioTracks.size shouldBe clip.audio.size
            val output = TestScratch.directory + "filmstrip-apple-remux-${clip.fileName}.mp4"
            finished(
              Composition(
                listOf(
                  Track(listOf(Clip(MediaSource.ofPath(fixture(clip.fileName)), effects = listOf(Brightness(0.1f))))),
                ),
              ),
              output,
            ).shouldBeInstanceOf<ExportStatus.Success>()
            frameOf(output, MIDDLE)
            NSFileManager.defaultManager.removeItemAtPath(output, error = null)
          }
        }
    }

  @Test
  fun `a vorbis track keeps its place and the track after it is read by its id`() =
    runTest(timeout = TIMEOUT) {
      val info = probe(RemuxFixtures.VorbisAacMatroska.fileName)

      info.audioTracks.map { it.id } shouldBe listOf(AudioTrackId(1), AudioTrackId(2))
      val heard =
        exported(MediaSource.ofPath(fixture(RemuxFixtures.VorbisAacMatroska.fileName)), AudioTrackId(2), "vorbis")
      assertHears(heard, AAC_TONE_HZ, listOf(VORBIS_TONE_HZ, AAC_TONE_HZ))
    }

  @Test
  fun `a transport stream is remuxed on iOS and has its three tracks`() =
    runTest(timeout = TIMEOUT) {
      val source = MediaSource.ofPath(fixture(ThreeAudioTs.fileName))

      val url = AppleScratch.openableUrl(source, leases, isIos = true).shouldNotBeNull()

      url.path.shouldNotBeNull().endsWith(".mp4") shouldBe true
      AVURLAsset(uRL = url, options = null).tracksWithMediaType(AVMediaTypeAudio).size shouldBe ThreeAudioTs.tracks.size
      AppleScratch.openableUrl(source, leases, isIos = false).shouldNotBeNull().path shouldBe
        fixture(ThreeAudioTs.fileName)
    }

  @Test
  fun `each remuxed source starts where the source read says`() =
    runTest(timeout = TIMEOUT) {
      listOf(
        RemuxFixtures.ThreeAudioMatroska,
        RemuxFixtures.HevcOpusMatroska,
        RemuxFixtures.H264FlacMatroska,
        RemuxFixtures.NtscBframesTs,
        RemuxFixtures.ThreeAudioTs,
      ).forEach { clip ->
        val url =
          AppleScratch
            .openableUrl(
              MediaSource.ofPath(fixture(clip.fileName)),
              leases,
              isIos = true,
            ).shouldNotBeNull()
        val asset = AVURLAsset(uRL = url, options = null)
        val tracks =
          (asset.tracksWithMediaType(AVMediaTypeVideo) + asset.tracksWithMediaType(AVMediaTypeAudio)).map {
            it as AVAssetTrack
          }
        val expected = (listOf(clip.video) + clip.audio).map { (it.start - clip.formatStart).inWholeMicroseconds / 1e6 }
        tracks.size shouldBe expected.size
        tracks.forEachIndexed { place, track ->
          val got = firstSampleStartOf(asset, track, place == 0).shouldNotBeNull()
          withClue("${clip.fileName} track $place") { abs(got - expected[place]) shouldBeLessThan START_TOLERANCE }
        }
      }
    }

  @Test
  fun `a frame at a b-frame time is the frame of the source`() =
    runTest(timeout = TIMEOUT) {
      val path = fixture(RemuxFixtures.NtscBframesTs.fileName)
      val remuxed =
        AppleScratch
          .openableUrl(
            MediaSource.ofPath(path),
            leases,
            isIos = true,
          ).shouldNotBeNull()
          .path
          .shouldNotBeNull()
      val output = TestScratch.directory + "filmstrip-apple-remux-bframes.mp4"
      finished(Composition(listOf(Track(listOf(Clip(MediaSource.ofPath(path)))))), output)
        .shouldBeInstanceOf<ExportStatus.Success>()

      (B_FRAME_SLOTS).forEach { slot ->
        val at = (slot * NTSC_FRAME_MICROS).toLong().microseconds
        withClue("slot $slot") {
          val source = if (readsTransportStream) frameOf(path, at) else frameOf(remuxed, at)
          val remuxedFrame = frameOf(remuxed, at)
          val exported = frameOf(output, at)
          listOf(0.2f to 0.2f, 0.5f to 0.5f, 0.8f to 0.8f).forEach { (x, y) ->
            remuxedFrame.average(x, y) shouldBe source.average(x, y)
            assertClose(exported.average(x, y), source.average(x, y), "slot $slot at $x $y of the export")
          }
        }
      }
      NSFileManager.defaultManager.removeItemAtPath(output, error = null)
    }

  private val readsTransportStream = Platform.osFamily != OsFamily.IOS

  private suspend fun probe(name: String): MediaInfo =
    filmstrip.probe(MediaSource.ofPath(fixture(name))).shouldBeInstanceOf<ProbeResult.Success>().info

  private suspend fun exported(
    source: MediaSource,
    track: AudioTrackId,
    name: String,
  ): AudioProbe {
    val output = TestScratch.directory + "filmstrip-apple-remux-$name.mp4"
    val status =
      finished(
        Composition(listOf(Track(listOf(Clip(source, effects = listOf(Brightness(0.1f)), audioTrack = track))))),
        output,
      )
    status.shouldBeInstanceOf<ExportStatus.Success>()
    return audioOf(output).also { NSFileManager.defaultManager.removeItemAtPath(output, error = null) }
  }

  private suspend fun finished(
    composition: Composition,
    output: String,
  ): ExportStatus =
    withContext(Dispatchers.Default) {
      NSFileManager.defaultManager.removeItemAtPath(output, error = null)
      filmstrip.export(composition, ExportSpec(), MediaSink.ofPath(output)).toList().last()
    }

  private fun assertHears(
    audio: AudioProbe,
    toneHz: Int,
    tones: List<Int>,
  ) {
    val heard = audio.toneOver(READING, WINDOW, toneHz)
    tones.filter { it != toneHz }.forEach { other ->
      val leaked = audio.toneOver(READING, WINDOW, other)
      withClue("$toneHz Hz read $heard against $leaked at $other Hz") {
        heard shouldBeGreaterThan
          leaked * CLEAR_OF_THE_OTHERS
      }
    }
  }

  private companion object {
    val TIMEOUT = 5.minutes
    val READING = 1.seconds
    val WINDOW = 200.milliseconds
    val MIDDLE: Duration = 1.seconds
    const val DURATION_SLACK_MS = 50
    const val START_TOLERANCE = 0.002
    const val NTSC_FRAME_MICROS = 33_366.667
    val B_FRAME_SLOTS = listOf(3, 7, 11, 19, 31)
    const val CLEAR_OF_THE_OTHERS = 10f
    const val AAC_TONE_HZ = 660
    const val VORBIS_TONE_HZ = 440
  }
}
