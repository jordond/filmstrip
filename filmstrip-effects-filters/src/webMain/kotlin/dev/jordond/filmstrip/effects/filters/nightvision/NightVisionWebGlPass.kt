package dev.jordond.filmstrip.effects.filters.nightvision

import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effect.WebGlStep
import kotlin.time.DurationUnit

internal fun nightVisionPass(nightVision: NightVision): WebGlPass =
  WebGlPass(
    NightVision.ID.value,
    listOf(
      WebGlStep(
        name = "phosphor",
        fragmentSource = NightVisionShader.FRAGMENT,
        reads = mapOf(NightVisionShader.TEXTURE to WebGlStep.INPUT),
      ) { time, width, height ->
        NightVisionShader.uniforms(nightVision, time.toDouble(DurationUnit.SECONDS), width, height) +
          (NightVisionShader.FLIP_V to floatArrayOf(1f))
      },
    ),
  )
