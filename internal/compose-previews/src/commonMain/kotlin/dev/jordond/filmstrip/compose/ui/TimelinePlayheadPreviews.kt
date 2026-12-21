package dev.jordond.filmstrip.compose.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import kotlin.time.Duration.Companion.seconds

@Preview
@Composable
private fun TimelinePlayheadPreview() {
  PreviewSurface {
    TimelinePlayhead(position = { 12.seconds }, scale = PreviewScale)
  }
}
