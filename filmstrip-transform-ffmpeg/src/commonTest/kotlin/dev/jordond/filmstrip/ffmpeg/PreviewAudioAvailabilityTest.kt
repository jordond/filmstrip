package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.lowering.LIVE_PROTOCOL
import dev.jordond.filmstrip.ffmpeg.internal.preview.carriesPreviewAudio
import dev.jordond.filmstrip.ffmpeg.internal.preview.offersPreviewAudio
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class PreviewAudioAvailabilityTest {
  @Test
  fun `a toolchain with the unix protocol carries preview audio`() {
    withProtocols(setOf(LIVE_PROTOCOL, "file")).carriesPreviewAudio() shouldBe true
  }

  @Test
  fun `a toolchain without the unix protocol carries none`() {
    withProtocols(setOf("file", "pipe", "tcp")).carriesPreviewAudio() shouldBe false
  }

  @Test
  fun `a toolchain that listed no protocols carries none`() {
    PREVIEW_TOOLCHAIN.carriesPreviewAudio() shouldBe false
  }

  @Test
  fun `a toolchain with the protocol offers no audio on a machine that cannot bind`() {
    withProtocols(setOf(LIVE_PROTOCOL)).offersPreviewAudio { false } shouldBe false
    withProtocols(setOf(LIVE_PROTOCOL)).offersPreviewAudio { true } shouldBe true
    withProtocols(setOf("file")).offersPreviewAudio { true } shouldBe false
  }

  private fun withProtocols(protocols: Set<String>): Toolchain =
    Toolchain(
      ffmpeg = PREVIEW_TOOLCHAIN.ffmpeg,
      ffprobe = PREVIEW_TOOLCHAIN.ffprobe,
      version = PREVIEW_TOOLCHAIN.version,
      filters = PREVIEW_TOOLCHAIN.filters,
      encoders = PREVIEW_TOOLCHAIN.encoders,
      inputProtocols = protocols,
    )
}
