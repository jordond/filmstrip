package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.internal.copyFormatDescription
import dev.jordond.filmstrip.media.remux.remuxToMp4
import dev.jordond.filmstrip.test.RemuxFixture
import dev.jordond.filmstrip.test.RemuxFixtures
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.value
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderStatusFailed
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.duration
import platform.AVFoundation.naturalTimeScale
import platform.AVFoundation.playable
import platform.AVFoundation.preferredTransform
import platform.AVFoundation.tracksWithMediaType
import platform.CoreAudioTypes.kAudioFormatAC3
import platform.CoreAudioTypes.kAudioFormatEnhancedAC3
import platform.CoreAudioTypes.kAudioFormatFLAC
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
import platform.CoreAudioTypes.kAudioFormatMPEGLayer3
import platform.CoreAudioTypes.kAudioFormatOpus
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMAudioFormatDescriptionGetStreamBasicDescription
import platform.CoreMedia.CMFormatDescriptionGetMediaSubType
import platform.CoreMedia.CMSampleBufferGetNumSamples
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.CoreMedia.CMTimeRangeMake
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.VideoToolbox.VTDecompressionSessionCreate
import platform.VideoToolbox.VTDecompressionSessionInvalidate
import platform.VideoToolbox.VTDecompressionSessionRefVar
import platform.posix.RTLD_NOW
import platform.posix.dlopen
import platform.posix.dlsym
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.round
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private const val VORBIS_PLACEHOLDER: UInt = 0x766F7262u
private const val TIMESCALE = 600
private const val RATE_96K = 96_000.0
private const val AUDIBLE = 1000
private const val VP9_CODEC: UInt = 0x76703039u
private const val VP9_START = "vp9_opus_webm.webm track 0"
private val VORBIS_SKIP = listOf("vorbis_aac_matroska.mkv track 1")

private const val AV1_REFERENCE_MP4 =
  "AAAAIGZ0eXBpc29tAAACAGlzb21hdjAxaXNvMm1wNDEAAAMObW9vdgAAAGxtdmhkAAAAAAAAAAAAAAAAAAAD6AAAAGQAAQAAAQAA" +
    "AAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAA" +
    "Al10cmFrAAAAXHRraGQAAAADAAAAAAAAAAAAAAABAAAAAAAAAGQAAAAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAA" +
    "AAAAAAAAAAAAAABAAAAAAEAAAABAAAAAAAAkZWR0cwAAABxlbHN0AAAAAAAAAAEAAABkAAAAAAABAAAAAAHVbWRpYQAAACBtZGhk" +
    "AAAAAAAAAAAAAAAAAAA8AAAABgBVxAAAAAAALWhkbHIAAAAAAAAAAHZpZGUAAAAAAAAAAAAAAABWaWRlb0hhbmRsZXIAAAABgG1p" +
    "bmYAAAAUdm1oZAAAAAEAAAAAAAAAAAAAACRkaW5mAAAAHGRyZWYAAAAAAAAAAQAAAAx1cmwgAAAAAQAAAUBzdGJsAAAArXN0c2QA" +
    "AAAAAAAAAQAAAJ1hdjAxAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAEAAQABIAAAASAAAAAAAAAABDkxhdmMgbGlic3Z0YXYxAAAA" +
    "AAAAAAAAAAAAAAAAAAAAGP//AAAAGWF2MUOBAAwACgsCAAAFVX/8AvgAQAAAAApmaWVsAQAAAAAQcGFzcAAAAAEAAAABAAAAFGJ0" +
    "cnQAAAAAAAAV4AAAFeAAAAAYc3R0cwAAAAAAAAABAAAAAwAAAgAAAAAUc3RzcwAAAAAAAAABAAAAAQAAAA9zZHRwAAAAACAYEAAA" +
    "ABxzdHNjAAAAAAAAAAEAAAABAAAAAwAAAAEAAAAgc3RzegAAAAAAAAAAAAAAAwAAAB0AAAAmAAAAAwAAABRzdGNvAAAAAAAAAAEA" +
    "AAM+AAAAPXVkdGEAAAA1bWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAbWRpcmFwcGwAAAAAAAAAAAAAAAAIaWxzdAAAAAhmcmVlAAAA" +
    "Tm1kYXQKCwIAAAVVf/xq+YBAMg4QAK4CBRQggQAACACQwDIRKAIAQAAAHYwAAAIAAAwAnBAyETACAAAASTsYAAAEACAMAJtwGgGY"

@OptIn(ExperimentalForeignApi::class, InternalFilmstripApi::class)
class RemuxAvFoundationMediaTest {
  private val fixtures =
    listOf(
      RemuxFixtures.ThreeAudioMatroska,
      RemuxFixtures.HevcOpusMatroska,
      RemuxFixtures.H264FlacMatroska,
      RemuxFixtures.Vp9OpusWebm,
      RemuxFixtures.VorbisAacMatroska,
      RemuxFixtures.ThreeAudioTs,
      RemuxFixtures.NtscBframesTs,
      RemuxFixtures.AudioCodecsMatroska,
      RemuxFixtures.Pcm96kMatroska,
      RemuxFixtures.Mpeg4AacMatroska,
      RemuxFixtures.Av1OpusMatroska,
      RemuxFixtures.RotatedMatroska,
    )

  private val av1Decodes: Boolean by lazy { referenceAv1Decodes() }

  @Test
  fun `a remuxed source lists its tracks in order and decodes them`() =
    runTest(timeout = 5.minutes) {
      for (clip in fixtures) withClue(clip.fileName) { check(clip) }
    }

  @Test
  fun `a remuxed track starts where the source read says`() =
    runTest(timeout = 5.minutes) {
      val drift = mutableListOf<String>()
      val skipped = mutableListOf<String>()
      val vp9 = vp9Decodes(remuxed(RemuxFixtures.Vp9OpusWebm))
      for (clip in fixtures) {
        val output = remuxed(clip)
        val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(output), options = null)
        val video = asset.tracksWithMediaType(AVMediaTypeVideo).map { it as AVAssetTrack }
        val audio = asset.tracksWithMediaType(AVMediaTypeAudio).map { it as AVAssetTrack }
        val tracks = video + audio
        val expected = (listOf(clip.video) + clip.audio).map { (it.start - clip.formatStart).seconds() }
        tracks.forEachIndexed { place, track ->
          val got = firstSampleStartOf(asset, track, place == 0)
          if (got == null) {
            skipped += "${clip.fileName} track $place"
            return@forEachIndexed
          }
          val scale = track.naturalTimeScale.toDouble()
          val read = round(got * scale).toLong()
          val want = round(expected[place] * scale).toLong()
          if (read != want) drift += "${clip.fileName} track $place read $read ticks expected $want at $scale Hz"
        }
        NSFileManager.defaultManager.removeItemAtPath(output, error = null)
      }
      drift shouldBe emptyList()
      val undecodable =
        (if (av1Decodes) emptyList() else listOf("av1_opus_matroska.mkv track 0")) +
          (if (vp9) emptyList() else listOf(VP9_START))
      skipped shouldContainExactlyInAnyOrder VORBIS_SKIP + undecodable
    }

  @Test
  fun `a 96 kHz PCM track decodes at 96 kHz`() =
    runTest(timeout = 5.minutes) {
      val output = remuxed(RemuxFixtures.Pcm96kMatroska)
      val tracks = audioTracksOf(output)
      tracks.map { sampleRateOf(it) } shouldBe listOf(RATE_96K, RATE_96K)
      val samples = pcm16Of(output, RATE_96K.toInt(), 2)
      withClue("one second of stereo") { samples.size shouldBe RATE_96K.toInt() * 2 }
      val loud = samples.count { kotlin.math.abs(it.toInt()) > AUDIBLE }
      withClue("a tone, not silence") { (loud > samples.size / 4).shouldBeTrue() }
      NSFileManager.defaultManager.removeItemAtPath(output, error = null)
    }

  private fun audioTracksOf(path: String): List<AVAssetTrack> =
    AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
      .tracksWithMediaType(AVMediaTypeAudio)
      .map { it as AVAssetTrack }

  private fun sampleRateOf(track: AVAssetTrack): Double {
    val description = track.copyFormatDescription() ?: error("the track has no format description")
    try {
      return CMAudioFormatDescriptionGetStreamBasicDescription(description)?.pointed?.mSampleRate ?: error("no rate")
    } finally {
      CFRelease(description)
    }
  }

  @Test
  fun `a rotated matroska keeps the turn of the same picture in an mp4`() =
    runTest(timeout = 5.minutes) {
      val output = remuxed(RemuxFixtures.RotatedMatroska)
      val remuxedTurn = turnOf(AVURLAsset(uRL = NSURL.fileURLWithPath(output), options = null))
      val mp4Turn = turnOf(AVURLAsset(uRL = NSURL.fileURLWithPath(fixture("rotated_mp4.mp4")), options = null))
      withClue("an mp4 of the same turn") {
        remuxedTurn shouldBe mp4Turn
        remuxedTurn shouldNotBe listOf(1.0, 0.0, 0.0, 1.0)
      }
      NSFileManager.defaultManager.removeItemAtPath(output, error = null)
    }

  private fun turnOf(asset: AVURLAsset): List<Double> {
    val track = asset.tracksWithMediaType(AVMediaTypeVideo).single() as AVAssetTrack
    return track.preferredTransform.useContents { listOf(a, b, c, d).map { round(it * 1000) / 1000.0 } }
  }

  private fun Duration.seconds(): Double = inWholeMicroseconds / 1_000_000.0

  @OptIn(ExperimentalEncodingApi::class)
  private fun referenceAv1Decodes(): Boolean {
    val path = TestScratch.directory + "av1-reference.mp4"
    SystemFileSystem.sink(Path(path)).buffered().use { it.write(Base64.decode(AV1_REFERENCE_MP4)) }
    try {
      val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
      val track = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack ?: return false
      return decodes(asset, track, 0.0, true)
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
  }

  private fun vp9Decodes(output: String): Boolean {
    val symbol = dlsym(dlopen(null, RTLD_NOW), "VTRegisterSupplementalVideoDecoderIfAvailable")
    symbol?.reinterpret<CFunction<(UInt) -> Unit>>()?.invoke(VP9_CODEC)
    val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(output), options = null)
    val track = asset.tracksWithMediaType(AVMediaTypeVideo).first() as AVAssetTrack
    val description = track.copyFormatDescription() ?: return false
    return memScoped {
      val session = alloc<VTDecompressionSessionRefVar>()
      val status = VTDecompressionSessionCreate(null, description, null, null, null, session.ptr)
      session.value?.let {
        VTDecompressionSessionInvalidate(it)
        CFRelease(it)
      }
      CFRelease(description)
      status == 0
    }
  }

  private suspend fun remuxed(clip: RemuxFixture): String {
    val output = TestScratch.directory + "remux-" + clip.fileName + ".mp4"
    SystemFileSystem.sink(Path(output)).buffered().use { sink ->
      remuxToMp4({ SystemFileSystem.source(Path(fixture(clip.fileName))).buffered() }, sink)
    }
    return output
  }

  private suspend fun check(clip: RemuxFixture) {
    val output = remuxed(clip)
    val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(output), options = null)
    val audio = asset.tracksWithMediaType(AVMediaTypeAudio).map { it as AVAssetTrack }
    withClue("audio tracks") { audio.size shouldBe clip.audio.size }
    clip.audio.forEachIndexed { place, expected ->
      withClue("audio place $place ${expected.codec}") {
        formatOf(audio[place]) shouldBe formatIdOf(expected.codec)
        if (expected.codec != "vorbis") {
          decodes(asset, audio[place], 0.0).shouldBeTrue()
          decodes(asset, audio[place], CMTimeGetSeconds(asset.duration) / 2).shouldBeTrue()
        }
      }
    }
    val video = asset.tracksWithMediaType(AVMediaTypeVideo).map { it as AVAssetTrack }
    withClue("video tracks") { video.size shouldBe 1 }
    val av1Undecodable = clip.video.codec == "av1" && !av1Decodes
    if (clip.video.codec != "vp9" && !av1Undecodable) {
      video.single().playable.shouldBeTrue()
      decodes(asset, video.single(), 0.0, true).shouldBeTrue()
      decodes(asset, video.single(), CMTimeGetSeconds(asset.duration) / 2, true).shouldBeTrue()
    }
    NSFileManager.defaultManager.removeItemAtPath(output, error = null)
  }

  private fun formatIdOf(codec: String): UInt =
    when (codec) {
      "aac" -> kAudioFormatMPEG4AAC
      "opus" -> kAudioFormatOpus
      "flac" -> kAudioFormatFLAC
      "vorbis" -> VORBIS_PLACEHOLDER
      "pcm_s16le", "pcm_f32le" -> kAudioFormatLinearPCM
      "mp3" -> kAudioFormatMPEGLayer3
      "ac3" -> kAudioFormatAC3
      "eac3" -> kAudioFormatEnhancedAC3
      else -> error("no format id for $codec")
    }

  private fun formatOf(track: AVAssetTrack): UInt {
    val description = track.copyFormatDescription() ?: error("the track has no format description")
    try {
      return CMFormatDescriptionGetMediaSubType(description)
    } finally {
      CFRelease(description)
    }
  }

  private fun decodes(
    asset: AVURLAsset,
    track: AVAssetTrack,
    from: Double,
    isVideo: Boolean = false,
  ): Boolean {
    val settings = decodedSettings(isVideo)
    val reader = AVAssetReader.assetReaderWithAsset(asset, error = null) ?: return false
    val output = AVAssetReaderTrackOutput(track = track, outputSettings = settings)
    reader.addOutput(output)
    reader.timeRange = CMTimeRangeMake(CMTimeMakeWithSeconds(from, TIMESCALE), CMTimeMakeWithSeconds(1.0, TIMESCALE))
    if (!reader.startReading()) return false
    val buffer = output.copyNextSampleBuffer()
    val ok = buffer != null && CMSampleBufferGetNumSamples(buffer) > 0 && reader.status != AVAssetReaderStatusFailed
    buffer?.let { CFRelease(it) }
    reader.cancelReading()
    return ok
  }
}
