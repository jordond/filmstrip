package dev.jordond.filmstrip.effects.filters.crt

import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effect.WebGlStep

internal fun crtPass(crt: Crt): WebGlPass =
  WebGlPass(
    Crt.ID.value,
    listOf(
      WebGlStep(
        name = "tube",
        fragmentSource = CrtShader.FRAGMENT,
        reads = mapOf(CrtShader.TEXTURE to WebGlStep.INPUT),
      ) { _, width, height -> CrtShader.uniforms(crt, width, height) },
    ),
  )
