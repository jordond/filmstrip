package dev.jordond.filmstrip.sample.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf

public val LocalReducedMotion: ProvidableCompositionLocal<Boolean?> = compositionLocalOf { null }

@Composable
public fun rememberReducedMotion(): Boolean = LocalReducedMotion.current ?: platformReducedMotion()

@Composable
internal expect fun platformReducedMotion(): Boolean
