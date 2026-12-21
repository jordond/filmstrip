package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.geometry.NormalizedRect

@Preview
@Composable
private fun VideoStagePreview() {
  PreviewSurface(height = PreviewStageHeight) {
    VideoStage(
      player = null,
      outputAspect = 16f / 9f,
      modifier = Modifier.padding(PreviewStagePadding),
      fallback = { Box(Modifier.fillMaxSize().background(PreviewFallbackColor)) },
    ) {
      CropBox(rect = NormalizedRect(0.15f, 0.1f, 0.85f, 0.9f), onRectChange = { })
    }
  }
}

private val PreviewStageHeight = 220.dp
private val PreviewStagePadding = 12.dp
private val PreviewFallbackColor = Color(0xFF33405C)
