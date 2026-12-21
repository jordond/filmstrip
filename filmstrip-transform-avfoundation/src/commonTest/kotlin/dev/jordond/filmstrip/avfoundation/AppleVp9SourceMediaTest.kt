package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.internal.copyFormatDescription
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import kotlinx.coroutines.test.runTest
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.VideoToolbox.VTDecompressionSessionCreate
import platform.VideoToolbox.VTDecompressionSessionInvalidate
import platform.VideoToolbox.VTDecompressionSessionRefVar
import platform.posix.RTLD_NOW
import platform.posix.dlopen
import platform.posix.dlsym
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleVp9SourceMediaTest : AppleExportCase() {
  private val leases = SourceLeases()

  @AfterTest
  fun giveBackClaims() {
    leases.close()
  }

  @Test
  fun `a VP9 source follows the decoder VideoToolbox has`() =
    runTest(timeout = 3.minutes) {
      val path = fixture("vp9_aac.mp4")
      followsDecoder(MediaSource.ofPath(path), path)
    }

  @Test
  fun `a VP9 webm source follows the decoder VideoToolbox has`() =
    runTest(timeout = 3.minutes) {
      val source = MediaSource.ofPath(fixture("vp9_opus_webm.webm"))
      val remuxed =
        AppleScratch
          .openableUrl(source, leases)
          .shouldNotBeNull()
          .path
          .shouldNotBeNull()
      followsDecoder(source, remuxed)
    }

  private suspend fun followsDecoder(
    source: MediaSource,
    path: String,
  ) {
    val probed = filmstrip.probe(source)

    val present = decoderExists(path)

    if (present) {
      withClue("the decoder is there, so the probe has to read the source") {
        probed
          .shouldBeInstanceOf<ProbeResult.Success>()
          .info.video
          ?.codec
          ?.name shouldBe "vp09"
      }
      transcodedExportMatchesSource(source, path)
    } else {
      untouchedTrimCopies(source)
      transcodeIsRefused(source)
    }
  }

  private suspend fun transcodedExportMatchesSource(
    source: MediaSource,
    path: String,
  ) {
    val composition =
      compositionOf {
        clip(source) { trim(0.seconds, 2.seconds) }
      }
    val output = TestScratch.directory + "filmstrip-apple-vp9-${path.substringAfterLast('/')}.mp4"
    filmstrip.exportOrFail(composition, ExportSpec(videoCodec = VideoCodec.H264), output)

    val at: Duration = MIDDLE
    val source = frameOf(path, at).average(YELLOW_BAR, UPPER)
    val exported = frameOf(output, at).average(YELLOW_BAR, UPPER)
    assertClose(exported, source, "the middle frame of the transcoded VP9 export")
    NSFileManager.defaultManager.removeItemAtPath(output, error = null)
  }

  private suspend fun untouchedTrimCopies(source: MediaSource) {
    val composition = compositionOf { clip(source) { trim(0.seconds, 1.seconds) } }

    val verdict = Filmstrip { avFoundationBackend() }.plan(composition, ExportSpec())

    verdict.shouldBeInstanceOf<Verdict.Capable>().plan.path shouldBe ExportPath.Copy
  }

  private suspend fun transcodeIsRefused(source: MediaSource) {
    val composition =
      compositionOf { clip(source) { trim(0.seconds, 1.seconds) } }

    val verdict = Filmstrip { avFoundationBackend() }.plan(composition, ExportSpec(videoCodec = VideoCodec.H264))

    verdict
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .single()
      .shouldBeInstanceOf<FilmstripError.DecoderRejectedInput>()
  }

  private fun decoderExists(path: String): Boolean {
    registerSupplementalVp9()
    val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
    val track = asset.tracksWithMediaType(AVMediaTypeVideo).first() as AVAssetTrack
    val description = track.copyFormatDescription() ?: error("the VP9 track carries no format description")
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

  private fun registerSupplementalVp9() {
    val symbol = dlsym(dlopen(null, RTLD_NOW), "VTRegisterSupplementalVideoDecoderIfAvailable") ?: return
    symbol.reinterpret<CFunction<(UInt) -> Unit>>().invoke(VP9)
  }

  private companion object {
    const val VP9 = 0x76703039u
    val MIDDLE = 1_000.milliseconds
    const val YELLOW_BAR = 0.55f
    const val UPPER = 0.3f
  }
}
