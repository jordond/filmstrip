package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.CoreImageEffect
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.RenderCapabilities
import kotlin.time.Duration

internal data class OpenShutter(
  val share: Double = 1.0,
) : EffectSpec {
  override val id: EffectId = EffectId("dev.jordond.filmstrip.test.openshutter")

  override fun motionShutter(): Duration = FULL_SHUTTER * share
}

internal class OpenShutterResolver : EffectResolver {
  override fun resolve(
    spec: EffectSpec,
    capabilities: RenderCapabilities,
    attributes: Attributes,
  ): EffectResolution? =
    if (spec is OpenShutter) EffectResolution.Resolved(PlatformEffect(CoreImageEffect { image, _ -> image })) else null
}
