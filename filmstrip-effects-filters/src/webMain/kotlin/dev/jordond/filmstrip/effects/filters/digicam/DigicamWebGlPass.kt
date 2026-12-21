package dev.jordond.filmstrip.effects.filters.digicam

import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effects.filters.internal.toWebGlSteps

internal fun digicamPass(digicam: Digicam): WebGlPass =
  WebGlPass(
    Digicam.ID.value,
    DigicamShader.steps(digicam).toWebGlSteps(mapOf(DigicamShader.FLIP_V to floatArrayOf(1f))),
  )
