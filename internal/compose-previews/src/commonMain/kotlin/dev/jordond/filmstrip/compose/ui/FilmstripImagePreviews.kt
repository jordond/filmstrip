package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.Filmstrip
import kotlin.time.Duration

@Preview
@Composable
private fun FilmstripImagePreview() {
  PreviewSurface(height = PREVIEW_HEIGHT) {
    FilmstripImage(
      renderer = Filmstrip(),
      composition = previewComposition(),
      at = Duration.ZERO,
      modifier = Modifier.size(width = PREVIEW_HEIGHT * PREVIEW_ASPECT, height = PREVIEW_HEIGHT),
      placeholder = { Box(Modifier.fillMaxSize().background(TimelineDefaults.colors().tile)) },
    )
  }
}

private val PREVIEW_HEIGHT = 90.dp
private const val PREVIEW_ASPECT = 16f / 9f
