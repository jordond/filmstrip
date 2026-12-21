@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.transform.internal.RESOLUTION_LADDER
import dev.jordond.filmstrip.webcodecs.internal.BROWSER_AUDIO_ENCODERS
import dev.jordond.filmstrip.webcodecs.internal.audioEncoderSupports
import dev.jordond.filmstrip.webcodecs.internal.browserCanRenderFloat
import dev.jordond.filmstrip.webcodecs.internal.browserEncodesHdrVp9
import dev.jordond.filmstrip.webcodecs.internal.encoderSupports
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.OffscreenCanvas
import dev.jordond.filmstrip.webcodecs.internal.interop.webCodecString
import dev.jordond.filmstrip.webcodecs.internal.renderCapabilities
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.test.Test

class BrowserCapabilitiesTest {
  @Test
  fun capabilitiesComeFromTheBrowser() =
    runTest {
      val result = filmstrip().capabilities()
      val capabilities =
        withClue("capabilities failed: $result") {
          result.shouldBeInstanceOf<CapabilitiesResult.Success>()
        }.capabilities

      withClue("a browser with WebCodecs reported no video encoder") { capabilities.video.isNotEmpty() shouldBe true }
      withClue(
        "VP9 is the codec every browser encoder reports, and this one reported ${capabilities.video.map { it.codec }}",
      ) {
        capabilities.video.any { it.codec == VideoCodec.Vp9 } shouldBe true
      }
    }

  @Test
  fun vp8AndAv1AreReportedExactlyWhereTheBrowserEncodesThem() =
    runTest {
      val result = filmstrip().capabilities()
      val reported =
        result
          .shouldBeInstanceOf<CapabilitiesResult.Success>()
          .capabilities.video
          .map { it.codec }

      for (codec in listOf(VideoCodec.Vp8, VideoCodec.Av1)) {
        val encodes = RESOLUTION_LADDER.any { size -> encoderSupports(webCodecString(codec, size), size) }
        withClue("$codec reported $reported") { (codec in reported) shouldBe encodes }
      }
    }

  @Test
  fun hdrEncodingIsClaimedWhenTheEncoderAndTheFloatFramebufferAreBothThere() =
    runTest {
      val result = filmstrip().capabilities()
      val capabilities =
        withClue("capabilities failed: $result") {
          result.shouldBeInstanceOf<CapabilitiesResult.Success>()
        }.capabilities

      withClue("the HDR claim and what this browser can actually do parted ways") {
        capabilities.supportsHdrEncoding shouldBe (browserCanRenderFloat() && browserEncodesHdrVp9())
      }
    }

  @Test
  fun everyAudioEncoderTheBrowserTakesIsListedAacFirst() =
    runTest {
      val result = filmstrip().capabilities()
      val capabilities =
        withClue("capabilities failed: $result") {
          result.shouldBeInstanceOf<CapabilitiesResult.Success>()
        }.capabilities
      val taken =
        BROWSER_AUDIO_ENCODERS
          .filter { (codec, encoder) -> audioEncoderSupports(codec, encoder.maxChannelCount) }
          .map { it.second }

      capabilities.audio shouldBe taken
      capabilities.audio
        .firstOrNull { it.codec == AudioCodec.Opus }
        ?.sampleRates
        ?.shouldBe(listOf(OPUS_RATE))
      val codecs = capabilities.audio.map { it.codec }
      if (AudioCodec.Aac in codecs && AudioCodec.Opus in codecs) {
        withClue("Opus was listed before AAC") {
          codecs.indexOf(AudioCodec.Aac) shouldBeLessThan codecs.indexOf(AudioCodec.Opus)
        }
      }
    }

  @Test
  fun aCancelledEncoderProbeCancelsRatherThanAnsweringNo() =
    runTest {
      var answered: Boolean? = null
      val job =
        launch {
          cancel()
          answered = encoderSupports(VP9_PROBE, Size(PROBE_SIDE, PROBE_SIDE))
        }
      job.join()

      withClue("a cancelled probe answered instead of cancelling") { answered.shouldBeNull() }
    }

  @Test
  fun theLongestTextureSideIsTheOneThisPageReports() {
    val gl =
      withClue("no WebGL2 context") {
        OffscreenCanvas(1, 1).getContext("webgl2", JsOptions().build()).shouldNotBeNull()
      }
    val reported =
      try {
        gl.getParameter(MAX_TEXTURE_SIZE)
      } finally {
        gl.getExtension("WEBGL_lose_context")?.loseContext()
      }

    renderCapabilities(encodesHdr = false).maxTextureSize shouldBe reported
    renderCapabilities(encodesHdr = true).maxTextureSize shouldBe reported
  }

  @Test
  fun theRenderCapabilitiesClaimAToneMapEitherWay() {
    renderCapabilities(encodesHdr = false).features.contains(RenderFeature.HdrToneMapping) shouldBe true
    renderCapabilities(encodesHdr = true).features.contains(RenderFeature.HdrToneMapping) shouldBe true
  }

  @Test
  fun anUnreadableUriIsRefusedRatherThanThrown() =
    runTest {
      val result = filmstrip().probe(MediaSource.Uri("blob:nothing"))
      withClue("the browser prober claimed to have read a blob that does not exist") {
        result.shouldBeInstanceOf<ProbeResult.Failure>()
      }
    }

  @Test
  fun aPathIsStillUnreadableOnceTheBackendIsRegistered() =
    runTest {
      filmstrip()
        .probe(MediaSource.Path("/tmp/clip.mp4"))
        .shouldBeInstanceOf<ProbeResult.Failure>()
        .error
        .shouldBeInstanceOf<FilmstripError.SourceUnreadable>()
    }

  @Test
  fun aBuilderWithoutDiscoveryNamesTheArtifactThisBackendRegistersAs() =
    runTest {
      val missing =
        Filmstrip { autoRegister(false) }
          .probe(MediaSource.Uri("blob:nothing"))
          .shouldBeInstanceOf<ProbeResult.Failure>()
          .error
          .shouldBeInstanceOf<FilmstripError.BackendMissing>()

      missing.artifact shouldBe
        filmstrip()
          .backends
          .single()
          .artifact
    }

  private fun filmstrip(): Filmstrip = Filmstrip { webCodecsBackend() }

  private companion object {
    const val MAX_TEXTURE_SIZE = 0x0D33
    const val VP9_PROBE = "vp09.00.10.08"
    const val PROBE_SIDE = 640
    const val OPUS_RATE = 48_000
  }
}
