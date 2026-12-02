package dev.jordond.filmstrip.effects.filters.bloom

import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effects.filters.internal.toWebGlSteps

internal fun bloomPass(bloom: Bloom): WebGlPass = WebGlPass(Bloom.ID.value, BloomShader.steps(bloom).toWebGlSteps())
