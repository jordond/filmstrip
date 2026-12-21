package dev.jordond.filmstrip.sample.ui

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.window.core.layout.WindowSizeClass.Companion.WIDTH_DP_MEDIUM_LOWER_BOUND

public enum class EditorLayout {
  Stacked,

  Tabletop,

  TwoPane,
}

@Composable
public fun currentEditorLayout(): EditorLayout {
  val info = currentWindowAdaptiveInfoV2()
  val wide = info.windowSizeClass.isWidthAtLeastBreakpoint(WIDTH_DP_MEDIUM_LOWER_BOUND)
  return when {
    wide -> EditorLayout.TwoPane
    info.windowPosture.isTabletop -> EditorLayout.Tabletop
    else -> EditorLayout.Stacked
  }
}
