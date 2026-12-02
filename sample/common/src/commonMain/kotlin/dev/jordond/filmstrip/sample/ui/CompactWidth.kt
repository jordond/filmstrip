package dev.jordond.filmstrip.sample.ui

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.window.core.layout.WindowSizeClass.Companion.WIDTH_DP_MEDIUM_LOWER_BOUND

@Composable
public fun isCompactWidth(): Boolean =
  !currentWindowAdaptiveInfoV2().windowSizeClass.isWidthAtLeastBreakpoint(WIDTH_DP_MEDIUM_LOWER_BOUND)

@Composable
public fun controlHeight(): Dp = if (isCompactWidth()) Tokens.sizeTouch else Tokens.sizeChip
