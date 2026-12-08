@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.internal.platformProber
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.audioCodecOf
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.webcodecs.internal.BROWSER_OPUS_ENCODER
import dev.jordond.filmstrip.webcodecs.internal.BrowserCapabilities
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportEngine
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.BrowserRender
import dev.jordond.filmstrip.webcodecs.internal.browserMaxTextureSide
import dev.jordond.filmstrip.webcodecs.internal.browserRenderOf
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.toUint8Array
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.js.ExperimentalWasmJsInterop

internal suspend fun renderOf(
  composition: Composition,
  spec: ExportSpec = ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None),
  textureSide: Int = browserMaxTextureSide(),
): BrowserRender {
  val resolved = engine().resolve(composition, spec).shouldBeInstanceOf<ResolveResult.Resolved>().composition
  return browserRenderOf(resolved, composition, textureSide)
}

internal fun autoAudioSpec(): ExportSpec = ExportSpec(videoCodec = VideoCodec.H264)

internal suspend fun plannedAudioOf(
  composition: Composition,
  spec: ExportSpec,
): AudioCodec {
  val codec = renderOf(composition, spec).audioCodec
  withClue("this browser encodes no audio, so the plan drops it") { codec shouldNotBe AudioCodec.None }
  return codec
}

internal fun shouldCarryAudioIn(
  success: ExportStatus.Success,
  planned: AudioCodec,
) {
  val written = withClue("the export reported no audio track") { success.info.audio.shouldNotBeNull() }
  withClue("the plan named $planned and the file carries ${written.codec}") {
    audioCodecOf(written.codec.kind) shouldBe planned
  }
}

internal fun opusOnlyEngine(): BrowserExportEngine =
  BrowserExportEngine(
    ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
    BrowserProber(),
  ) {
    val device = BrowserCapabilities().capabilities()
    DeviceCapabilities(
      video = device.video,
      audio = listOf(BROWSER_OPUS_ENCODER),
      supportsHdrEncoding = device.supportsHdrEncoding,
      concurrentSessionBudget = device.concurrentSessionBudget,
    )
  }

internal fun greyFrame(
  index: Int,
  width: Int = 64,
  height: Int = 64,
  frameRate: FrameRate = FrameRate.of(30),
): VideoSample {
  val pixels = ByteArray(width * height * 4) { if (it % 4 == 3) -1 else GREY }
  return VideoSample(
    pixels.toUint8Array(),
    JsOptions()
      .put("format", "RGBA")
      .put("codedWidth", width)
      .put("codedHeight", height)
      .put("timestamp", index.toDouble() / frameRate.toDouble())
      .put("duration", 1.0 / frameRate.toDouble())
      .build(),
  )
}

internal fun engine(): BrowserExportEngine =
  BrowserExportEngine(
    ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
    stillAwareProber(),
  )

private fun stillAwareProber(): MediaProber {
  val browser = BrowserProber()
  val pictures = platformProber()
  return MediaProber { source -> if (source is MediaSource.Image) pictures.probe(source) else browser.probe(source) }
}

private const val GREY: Byte = 120
