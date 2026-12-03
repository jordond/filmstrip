package dev.jordond.filmstrip.compose.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.compose.rememberFilmstripFrames

@Preview
@Composable
private fun TimelineStripPreview() {
  val frames =
    rememberFilmstripFrames(
      renderer = Filmstrip(),
      composition = previewComposition(),
      positions = emptyList(),
      heightPx = null,
    )

  PreviewSurface {
    TimelineStrip(frames = frames, grid = StripGrid(PreviewScale, tileWidthPx = 46))
  }
}
