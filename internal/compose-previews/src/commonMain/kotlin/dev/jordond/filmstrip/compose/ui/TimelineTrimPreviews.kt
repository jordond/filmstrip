package dev.jordond.filmstrip.compose.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import dev.jordond.filmstrip.edit.TimeRange
import kotlin.time.Duration.Companion.seconds

@Preview
@Composable
private fun TimelineTrimPreview() {
  PreviewSurface {
    TimelineTrim(range = TimeRange.of(6.seconds, 20.seconds), scale = PreviewScale, onRangeChange = { })
  }
}

@Preview
@Composable
private fun TimelineTrimOpenEndedPreview() {
  PreviewSurface {
    TimelineTrim(range = TimeRange.from(9.seconds), scale = PreviewScale, onRangeChange = { })
  }
}
