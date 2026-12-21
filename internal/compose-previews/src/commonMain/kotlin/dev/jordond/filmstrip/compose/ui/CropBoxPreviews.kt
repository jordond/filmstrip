package dev.jordond.filmstrip.compose.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size

@Preview
@Composable
private fun CropBoxPreview() {
  PreviewSurface(height = PreviewCropHeight) {
    CropBox(
      rect = NormalizedRect(0.15f, 0.1f, 0.85f, 0.9f),
      onRectChange = { },
      output = Size(1920, 1080),
    )
  }
}

@Preview
@Composable
private fun CropBoxFixedAspectPreview() {
  PreviewSurface(height = PreviewCropHeight) {
    CropBox(
      rect = NormalizedRect(0.2f, 0.1f, 0.8f, 0.7f),
      onRectChange = { },
      output = Size(1920, 1080),
      constraint = CropConstraint.FixedAspect(ratio = 1f, minWidth = 0.15f),
    )
  }
}

private val PreviewCropHeight = 300.dp
