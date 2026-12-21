package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.IDENTITY_NOT_444_REASON
import dev.jordond.filmstrip.color.YcbcrReading
import dev.jordond.filmstrip.color.nearestReadable
import dev.jordond.filmstrip.color.ycbcrReading
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.AppleStillSamples
import dev.jordond.filmstrip.test.CicpTag
import kotlin.time.Duration.Companion.seconds

internal fun overlayResolution(bytes: ByteArray): EffectResolution {
  val overlay = ImageOverlay(image = ImageSource.ofBytes(bytes), corner = Corner.TopStart)
  return checkNotNull(BuiltInEffectResolver().resolve(overlay, CAPABILITIES, ATTRIBUTES))
}

internal fun refusalOf(
  nclx: CicpTag,
  unsubsampled: Boolean,
  bitDepth: Int,
): String? {
  if (AppleStillSamples.decoderMatrix(nclx, unsubsampled, bitDepth) != null) return null
  val reading = ycbcrReading(nclx.matrix, nclx.primaries, nclx.transfer)
  if (reading is YcbcrReading.Refused) return reading.reason
  if (nclx.matrix == IDENTITY && !unsubsampled) return IDENTITY_NOT_444_REASON
  return pastBound(checkNotNull(reading.nearestReadable(AppleStillSamples.READABLE_MATRICES - IDENTITY)))
}

internal fun OverlayPixels.centreSamples(): ShortArray? {
  val samples = stored ?: return null
  val centre = (size.height / 2 * size.width + size.width / 2) * CHANNELS
  return samples.copyOfRange(centre, centre + CHANNELS)
}

internal fun describe(resolution: EffectResolution): String =
  when (resolution) {
    is EffectResolution.Unsupported -> "unsupported: ${resolution.message}"
    is EffectResolution.Failed -> "failed: ${resolution.error.message}"
    is EffectResolution.Degraded -> "degraded: ${resolution.causes.map { it.message }}"
    is EffectResolution.Resolved -> "resolved"
  }

private const val IDENTITY = 0
private const val CHANNELS = 4
private val FRAME = Size(64, 64)

private val ATTRIBUTES =
  Attributes(
    inputSize = FRAME,
    outputSize = FRAME,
    layoutSize = FRAME,
    colorSpace = ColorSpace.Bt709,
    hdrTransfer = null,
    frameRate = FrameRate.of(30),
    span = TimeRange.of(0.seconds, 1.seconds),
    opaque = NormalizedRect.Full,
    previewClock = null,
    storedSize = FRAME,
  )

private val CAPABILITIES =
  RenderCapabilities(
    api = RenderApi.Metal,
    supportsFragmentShader = true,
    supportsComputeShader = true,
    supportsHdr = false,
    colorSpaces = setOf(ColorSpace.Bt709),
    maxTextureSize = 8_192,
    features = emptySet(),
  )
