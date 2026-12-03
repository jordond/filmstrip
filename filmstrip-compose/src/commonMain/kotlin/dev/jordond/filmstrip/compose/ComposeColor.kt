package dev.jordond.filmstrip.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.jordond.filmstrip.color.ArgbColor

/**
 * Converts this Compose colour to the [ArgbColor] filmstrip's edit model takes.
 *
 * The colour is converted to sRGB first, so a colour in a wider space is clipped to sRGB's gamut.
 *
 * @return The colour packed as `0xAARRGGBB`.
 */
public fun Color.toArgbColor(): ArgbColor = ArgbColor(toArgb())

/**
 * Converts this [ArgbColor] to a Compose colour in sRGB.
 *
 * Every channel and alpha carry over unchanged.
 *
 * @return The Compose colour.
 */
public fun ArgbColor.toColor(): Color = Color(argb)
