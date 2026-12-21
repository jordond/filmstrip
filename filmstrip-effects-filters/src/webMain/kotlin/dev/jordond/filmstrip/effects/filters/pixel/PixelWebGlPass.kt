package dev.jordond.filmstrip.effects.filters.pixel

import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effect.WebGlStep

internal fun pixelPass(pixel: Pixel): WebGlPass =
  WebGlPass(
    pixelProgramKey(pixel.palette),
    listOf(
      WebGlStep(
        name = "cells",
        fragmentSource = PixelShader.fragment(pixel.palette),
        reads = mapOf(PixelShader.TEXTURE to WebGlStep.INPUT),
      ) { _, width, height -> PixelShader.uniforms(pixel, width, height) + (PixelShader.FLIP_V to floatArrayOf(1f)) },
    ),
  )

internal fun pixelProgramKey(palette: PixelPalette?): String =
  if (palette == null) {
    "${Pixel.ID}/levels"
  } else {
    "${Pixel.ID}/" + palette.colors.joinToString("-") { (it and RGB_MASK).toString(HEX).padStart(HEX_DIGITS, '0') }
  }

private const val RGB_MASK = 0xFFFFFF
private const val HEX = 16
private const val HEX_DIGITS = 6
