package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview

@Preview
@Composable
private fun TimelineRulerPreview() {
  PreviewSurface(height = TimelineDefaults.RulerHeight) {
    TimelineRuler(scale = PreviewScale)
  }
}

@Preview
@Composable
private fun TimelineRulerZoomedInPreview() {
  PreviewSurface(height = TimelineDefaults.RulerHeight) {
    TimelineRuler(scale = TimelineScale(PreviewDuration, pixelsPerSecond = 240f))
  }
}
