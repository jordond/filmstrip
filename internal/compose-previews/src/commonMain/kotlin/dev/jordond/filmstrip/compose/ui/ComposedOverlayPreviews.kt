package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.compose.overlay.OverlayTransform
import dev.jordond.filmstrip.geometry.Anchor

@Preview
@Composable
private fun ComposedOverlayPreview() {
  PreviewSurface(height = PreviewElementHeight) {
    VideoStage(player = null, outputAspect = 16f / 9f) {
      ComposedOverlay(
        transform = OverlayTransform(Anchor(0.4f, 0.5f), scale = 1.2f, rotationDegrees = -12f),
        onTransformChange = { },
        selected = true,
      ) {
        Box(Modifier.size(160.dp, 48.dp).background(PreviewPlate))
      }
    }
  }
}

private val PreviewElementHeight = 180.dp
private val PreviewPlate = Color(0xCCE8C15A)
