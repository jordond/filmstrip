package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.webcodecs.BROWSER_AAC_ENCODER
import dev.jordond.filmstrip.webcodecs.webCodecsExportEngine
import io.kotest.matchers.types.shouldBeInstanceOf

internal suspend fun pageDevice(): DeviceCapabilities =
  webCodecsExportEngine(CONTRACT_COMPONENTS)
    .capabilities()
    .shouldBeInstanceOf<CapabilitiesResult.Success>()
    .capabilities

internal suspend fun pageDeviceWith(audio: List<AudioEncoderCapability>): DeviceCapabilities {
  val page = pageDevice()
  return DeviceCapabilities(page.video, audio, page.supportsHdrEncoding, page.concurrentSessionBudget)
}

internal suspend fun pageDeviceWithAac(): DeviceCapabilities = pageDeviceWith(listOf(BROWSER_AAC_ENCODER))
