package dev.jordond.filmstrip.compose.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.effects.overlay.OverlayPlacement
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.geometry.Size

@Preview
@Composable
private fun OverlayHandlePreview() {
  PreviewSurface(height = PreviewHandleHeight) {
    VideoStage(player = null, outputAspect = 16f / 9f) {
      OverlayHandle(
        placement =
          OverlayPlacement(
            size = Size(96, 40),
            overlayAnchor = Anchor.BottomEnd,
            frameAnchor = Anchor(0.94f, 0.9f),
          ),
        onFrameAnchorChange = { },
        output = Size(320, 180),
      )
    }
  }
}

private val PreviewHandleHeight = 180.dp
